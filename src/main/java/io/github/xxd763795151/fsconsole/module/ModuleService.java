package io.github.xxd763795151.fsconsole.module;

import io.github.xxd763795151.fsconsole.collector.Capability;
import io.github.xxd763795151.fsconsole.collector.CapabilityService;
import io.github.xxd763795151.fsconsole.collector.CollectorScheduler;
import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.MaskUtils;
import io.github.xxd763795151.fsconsole.common.Validators;
import io.github.xxd763795151.fsconsole.esl.CommandAuthorizer;
import io.github.xxd763795151.fsconsole.esl.CommandRequest;
import io.github.xxd763795151.fsconsole.esl.CommandResult;
import io.github.xxd763795151.fsconsole.esl.CommandRisk;
import io.github.xxd763795151.fsconsole.esl.EslCommandGateway;
import io.github.xxd763795151.fsconsole.esl.parser.ModuleParser;
import io.github.xxd763795151.fsconsole.node.dto.NodeInfo;
import io.github.xxd763795151.fsconsole.security.LoginUser;
import io.github.xxd763795151.fsconsole.system.audit.AuditContext;
import io.github.xxd763795151.fsconsole.system.audit.Audited;
import io.github.xxd763795151.fsconsole.system.setting.Setting;
import io.github.xxd763795151.fsconsole.system.setting.SettingsService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Locale;

/**
 * 模块查询与运行态操作。查询经调度中心执行 show modules（重型命令，带缓存与请求合并）；
 * 加载 / 卸载 / 重载按与控制台相同的分级授权（含关键模块保护），完成后重新查询并重新探测节点能力。
 */
@Service
public class ModuleService {

    private final EslCommandGateway gateway;
    private final SettingsService settings;
    private final CommandAuthorizer authorizer;
    private final CollectorScheduler collector;
    private final CapabilityService capabilities;

    public ModuleService(EslCommandGateway gateway, SettingsService settings, CommandAuthorizer authorizer,
                         CollectorScheduler collector, CapabilityService capabilities) {
        this.gateway = gateway;
        this.settings = settings;
        this.authorizer = authorizer;
        this.collector = collector;
        this.capabilities = capabilities;
    }

    /**
     * @param protectedModules 当前已加载模块中受保护（禁止卸载 / 重载）的模块
     */
    public record ModuleList(long nodeId, String nodeName, List<ModuleParser.ModuleInfo> modules, Instant fetchedAt,
                             boolean cached, List<String> protectedModules) {
    }

    public enum Action { LOAD, UNLOAD, RELOAD }

    /**
     * @param modules 操作后重新查询到的模块列表；重新查询失败时为 null
     */
    public record OpResult(long nodeId, String nodeName, String command, String riskLevel, String output,
                           long durationMs, ModuleList modules, String note) {
    }

    public ModuleList list(NodeInfo node, boolean refresh) {
        CommandResult r = gateway.executeSync(CommandRequest.api(node.id(), "show modules as json").heavy()
                .cache(settings.seconds(Setting.CACHE_MODULE_SEC)).refresh(refresh).build());
        if (!r.ok()) {
            throw new BizException(HttpStatus.BAD_GATEWAY, "查询模块失败: " + r.text());
        }
        try {
            List<ModuleParser.ModuleInfo> modules = ModuleParser.parse(r.body());
            List<String> protectedModules = modules.stream().map(ModuleParser.ModuleInfo::name)
                    .filter(authorizer::isProtectedModule).toList();
            return new ModuleList(node.id(), node.name(), modules, r.executedAt(), r.cached(), protectedModules);
        } catch (IllegalArgumentException e) {
            throw new BizException(HttpStatus.BAD_GATEWAY, e.getMessage());
        }
    }

    /**
     * 本地等待超时（504）不代表远端已停止；卸载大型模块可能耗时较长，此时应稍后重新查询模块列表确认结果。
     */
    @Audited(value = "MODULE_CONTROL", node = "#node.id()", target = "#module", detail = "#action.name()")
    public OpResult control(LoginUser user, NodeInfo node, String module, Action action, boolean confirmed) {
        Validators.identifier(module, "模块名");
        capabilities.requireNotUnsupported(node, Capability.MODULE_CONTROL);
        String cmd = action.name().toLowerCase(Locale.ROOT) + " " + module;
        CommandRisk risk = authorizer.authorizeOperation(user, cmd, node.name(), confirmed);
        CommandResult r;
        try {
            r = gateway.executeSync(CommandRequest.api(node.id(), cmd)
                    .timeout(Duration.ofSeconds(settings.intValue(Setting.CONTROL_OP_TIMEOUT_SEC))).build());
        } finally {
            afterChange(node, module);
        }
        String output = MaskUtils.maskAuth(r.text());
        AuditContext.result(MaskUtils.truncate(output, 200));
        if (!r.ok()) {
            throw new BizException(HttpStatus.UNPROCESSABLE_ENTITY, "FreeSWITCH 返回错误: " + output);
        }
        ModuleList after;
        try {
            after = list(node, true);
        } catch (RuntimeException e) {
            after = null;
        }
        String note = switch (action) {
            case LOAD -> "模块已加载，节点能力将重新探测";
            case UNLOAD -> "模块已卸载，依赖该模块的功能将不可用；节点能力将重新探测";
            case RELOAD -> "模块已重载，节点能力将重新探测";
        };
        return new OpResult(node.id(), node.name(), cmd, risk.level().name(), output, r.durationMs(), after, note);
    }

    private void afterChange(NodeInfo node, String module) {
        gateway.invalidate(node.id(), "show modules", "module_exists");
        collector.requestResync(node.id(), CollectorScheduler.Task.CAPABILITY);
        if ("mod_sofia".equalsIgnoreCase(module)) {
            gateway.invalidate(node.id(), "sofia");
            collector.requestResync(node.id(), CollectorScheduler.Task.SOFIA, CollectorScheduler.Task.GATEWAY);
        }
    }
}
