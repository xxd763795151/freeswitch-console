package io.github.xxd763795151.fsconsole.sip;

import io.github.xxd763795151.fsconsole.collector.Capability;
import io.github.xxd763795151.fsconsole.collector.CapabilityService;
import io.github.xxd763795151.fsconsole.collector.CollectorScheduler;
import io.github.xxd763795151.fsconsole.collector.NodeRuntimeCache;
import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.MaskUtils;
import io.github.xxd763795151.fsconsole.common.Validators;
import io.github.xxd763795151.fsconsole.esl.CommandAuthorizer;
import io.github.xxd763795151.fsconsole.esl.CommandRequest;
import io.github.xxd763795151.fsconsole.esl.CommandResult;
import io.github.xxd763795151.fsconsole.esl.CommandRisk;
import io.github.xxd763795151.fsconsole.esl.EslCommandGateway;
import io.github.xxd763795151.fsconsole.esl.parser.SofiaParser.ProfileSummary;
import io.github.xxd763795151.fsconsole.esl.parser.SofiaParser.Registration;
import io.github.xxd763795151.fsconsole.node.dto.NodeInfo;
import io.github.xxd763795151.fsconsole.security.LoginUser;
import io.github.xxd763795151.fsconsole.system.audit.AuditContext;
import io.github.xxd763795151.fsconsole.system.audit.Audited;
import io.github.xxd763795151.fsconsole.system.setting.Setting;
import io.github.xxd763795151.fsconsole.system.setting.SettingsService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.TreeSet;

/**
 * Profile / 网关 / 注册的运行态操作。每个操作先拼出实际下发的 sofia 命令，再按与控制台相同的分级授权
 * （{@link CommandAuthorizer#authorizeOperation}），因此可视化入口与原始命令不会互相绕过；
 * 成功后使相关缓存失效并请求后台补采，返回值只代表 FreeSWITCH 已接受命令，最终状态以补采结果为准。
 * 不涉及任何 XML 持久化配置的修改。
 */
@Service
public class SipControlService {

    private final EslCommandGateway gateway;
    private final CommandAuthorizer authorizer;
    private final SipService sipService;
    private final NodeRuntimeCache runtimeCache;
    private final CollectorScheduler collector;
    private final CapabilityService capabilities;
    private final SettingsService settings;

    public SipControlService(EslCommandGateway gateway, CommandAuthorizer authorizer, SipService sipService,
                             NodeRuntimeCache runtimeCache, CollectorScheduler collector, CapabilityService capabilities,
                             SettingsService settings) {
        this.gateway = gateway;
        this.authorizer = authorizer;
        this.sipService = sipService;
        this.runtimeCache = runtimeCache;
        this.collector = collector;
        this.capabilities = capabilities;
        this.settings = settings;
    }

    public enum ProfileAction { START, RESCAN, STOP, RESTART }

    public enum GatewayAction { REGISTER, UNREGISTER, KILL }

    /** 按 Call-ID 清理单个注册，或清理该用户在该 Profile 上的全部注册。 */
    public enum FlushScope { CALL_ID, USER }

    /**
     * @param note 对结果含义的说明（例如“已提交，状态以后续采集为准”）
     */
    public record OpResult(long nodeId, String nodeName, String command, String riskLevel, String output,
                           long durationMs, Instant executedAt, String note) {
    }

    public record KnownProfile(String name, boolean running, String state) {
    }

    // ------------------------------------------------------------------ profiles

    /** 当前运行的 Profile 与曾经运行过（已停止）的 Profile。停止的 Profile 不出现在 sofia xmlstatus 中。 */
    public List<KnownProfile> knownProfiles(NodeInfo node) {
        List<ProfileSummary> running = runtimeCache.profiles(node.id());
        Set<String> names = new TreeSet<>(runtimeCache.knownProfiles(node.id()));
        running.forEach(p -> names.add(p.name()));
        List<KnownProfile> result = new ArrayList<>();
        for (String name : names) {
            ProfileSummary p = running.stream().filter(x -> x.name().equals(name)).findFirst().orElse(null);
            result.add(new KnownProfile(name, p != null, p == null ? "未运行（曾运行）" : p.state()));
        }
        return result;
    }

    @Audited(value = "PROFILE_CONTROL", node = "#node.id()", target = "#profile", detail = "#action.name()")
    public OpResult profile(LoginUser user, NodeInfo node, String profile, ProfileAction action, boolean confirmed) {
        Validators.identifier(profile, "Profile");
        capabilities.requireNotUnsupported(node, Capability.SOFIA_CONTROL);
        String cmd = "sofia profile " + profile + " " + action.name().toLowerCase(Locale.ROOT);
        CommandRisk risk = authorizer.authorizeOperation(user, cmd, node.name(), confirmed);
        CommandResult r = execute(node, cmd);
        String note = switch (action) {
            case START -> "已提交启动，Profile 状态以后续采集为准";
            case RESCAN -> "已重新扫描 Profile 配置（新增网关会被加载，已有网关参数不一定生效）";
            case STOP -> "已提交停止，该 Profile 上的注册与通话将中断；状态以后续采集为准";
            case RESTART -> "已提交重启，该 Profile 上的注册与通话将中断；状态以后续采集为准";
        };
        return result(node, cmd, risk, r, note);
    }

    // ------------------------------------------------------------------ gateways

    /**
     * FreeSWITCH 按名称全局查找网关（不区分 Profile），因此操作前重新查询网关并核对其所属 Profile，
     * 避免在 Profile A 的名义下操作了 Profile B 的同名网关。
     */
    @Audited(value = "GATEWAY_CONTROL", node = "#node.id()", target = "#profile + '/' + #name", detail = "#action.name()")
    public OpResult gateway(LoginUser user, NodeInfo node, String profile, String name, GatewayAction action,
                            boolean confirmed) {
        Validators.identifier(profile, "Profile");
        Validators.gatewayName(name);
        capabilities.requireNotUnsupported(node, Capability.SOFIA_CONTROL);
        String verb = switch (action) {
            case REGISTER -> "register";
            case UNREGISTER -> "unregister";
            case KILL -> "killgw";
        };
        String cmd = "sofia profile " + profile + " " + verb + " " + name;
        // 先做授权与确认，再核对网关归属（确认前不发查询）
        CommandRisk risk = authorizer.authorizeOperation(user, cmd, node.name(), confirmed);
        SipService.GatewayRow current = sipService.gatewayDetail(node, null, name, true);
        if (!profile.equals(current.profile())) {
            throw BizException.notFound("网关 " + name + " 属于 Profile " + current.profile() + "，不属于 " + profile);
        }
        CommandResult r = execute(node, cmd);
        String note = switch (action) {
            case REGISTER -> "已发送注册请求，注册结果以网关状态事件 / 后续采集为准";
            case UNREGISTER -> "已发送注销请求，网关状态以后续采集为准";
            case KILL -> "已从运行态删除网关（不修改 XML 配置，重新扫描 Profile 后可恢复）";
        };
        return result(node, cmd, risk, r, note);
    }

    // ------------------------------------------------------------------ registrations

    /**
     * 清理 FreeSWITCH 中的注册记录（终端会按自身周期重新注册）。操作前重新查询并确认目标注册仍然存在。
     * FreeSWITCH 将含 @ 的参数解释为 user@host，因此含 @ 的 Call-ID 不能按 Call-ID 精确清理。
     */
    @Audited(value = "REGISTRATION_FLUSH", node = "#node.id()", target = "#profile + '/' + #sipUser", detail = "#scope?.name()")
    public OpResult flushRegistration(LoginUser user, NodeInfo node, String profile, String sipUser, String callId,
                                      FlushScope scope, boolean confirmed) {
        Validators.identifier(profile, "Profile");
        Validators.require(Validators.SIP_TOKEN, sipUser, "用户");
        Validators.require(Validators.CALL_ID, callId, "Call-ID");
        capabilities.requireNotUnsupported(node, Capability.SOFIA_CONTROL);
        FlushScope s = scope == null ? FlushScope.CALL_ID : scope;
        if (s == FlushScope.CALL_ID && callId.contains("@")) {
            throw BizException.badRequest("该 Call-ID 含 @，FreeSWITCH 会按 user@host 解释，无法按 Call-ID 精确清理；"
                    + "如需清理请选择“清理该用户在此 Profile 的全部注册”");
        }
        if (s == FlushScope.USER && !sipUser.contains("@")) {
            throw BizException.badRequest("按用户清理需要 user@host 形式的用户");
        }
        String cmd = "sofia profile " + profile + " flush_inbound_reg " + (s == FlushScope.CALL_ID ? callId : sipUser);
        // 先授权与确认，确认后再重新查询，确认目标注册仍然存在
        CommandRisk risk = authorizer.authorizeOperation(user, cmd, node.name(), confirmed);
        int at = sipUser.indexOf('@');
        String userPart = at > 0 ? sipUser.substring(0, at) : sipUser;
        Registration reg = sipService.findRegistration(node, profile, userPart, x -> callId.equals(x.callId()));
        if (reg == null) {
            reg = sipService.findRegistration(node, profile, null, x -> callId.equals(x.callId()));
        }
        if (reg == null) {
            throw BizException.conflict("注册记录已失效或已变化，请刷新注册列表后重试");
        }
        if (s == FlushScope.USER && !sipUser.equalsIgnoreCase(reg.user())) {
            throw BizException.conflict("注册记录的用户与所选用户不一致，请刷新注册列表后重试");
        }
        CommandResult r = execute(node, cmd);
        gateway.invalidate(node.id(), "sofia xmlstatus profile " + profile + " reg");
        return result(node, cmd, risk, r, s == FlushScope.CALL_ID
                ? "已清理该注册记录；终端会按自身注册周期重新注册"
                : "已清理该用户在此 Profile 上的全部注册记录；终端会按自身注册周期重新注册");
    }

    // ------------------------------------------------------------------ internals

    private CommandResult execute(NodeInfo node, String cmd) {
        CommandResult r = gateway.executeSync(CommandRequest.api(node.id(), cmd)
                .timeout(Duration.ofSeconds(settings.intValue(Setting.CONTROL_OP_TIMEOUT_SEC))).build());
        gateway.invalidate(node.id(), "sofia xmlstatus");
        collector.requestResync(node.id(), CollectorScheduler.Task.SOFIA, CollectorScheduler.Task.GATEWAY);
        if (failed(r)) {
            throw new BizException(HttpStatus.UNPROCESSABLE_ENTITY, "FreeSWITCH 返回错误: " + MaskUtils.maskAuth(r.text()));
        }
        return r;
    }

    /** sofia 的失败输出不一定以 -ERR 开头（例如 Invalid Profile / Invalid gateway / Failure starting）。 */
    public static boolean failed(CommandResult r) {
        if (!r.ok()) {
            return true;
        }
        String t = r.text().toLowerCase(Locale.ROOT);
        return t.startsWith("invalid") || t.startsWith("failure") || t.startsWith("error") || t.contains("no such");
    }

    private static OpResult result(NodeInfo node, String cmd, CommandRisk risk, CommandResult r, String note) {
        String output = MaskUtils.maskAuth(r.text());
        AuditContext.result(MaskUtils.truncate(output, 200));
        return new OpResult(node.id(), node.name(), cmd, risk.level().name(), StringUtils.hasText(output) ? output : "+OK",
                r.durationMs(), r.executedAt(), note);
    }
}
