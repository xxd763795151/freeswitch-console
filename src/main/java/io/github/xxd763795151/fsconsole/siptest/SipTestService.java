package io.github.xxd763795151.fsconsole.siptest;

import com.baomidou.mybatisplus.core.conditions.query.QueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.github.xxd763795151.fsconsole.collector.NodeRuntimeCache;
import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.PageResult;
import io.github.xxd763795151.fsconsole.common.Validators;
import io.github.xxd763795151.fsconsole.esl.CommandAuthorizer;
import io.github.xxd763795151.fsconsole.esl.CommandRequest;
import io.github.xxd763795151.fsconsole.esl.CommandResult;
import io.github.xxd763795151.fsconsole.esl.EslCommandGateway;
import io.github.xxd763795151.fsconsole.esl.RiskLevel;
import io.github.xxd763795151.fsconsole.esl.parser.SofiaParser;
import io.github.xxd763795151.fsconsole.esl.parser.SofiaParser.Registration;
import io.github.xxd763795151.fsconsole.node.dto.NodeInfo;
import io.github.xxd763795151.fsconsole.security.LoginUser;
import io.github.xxd763795151.fsconsole.system.audit.AuditContext;
import io.github.xxd763795151.fsconsole.system.audit.Audited;
import io.github.xxd763795151.fsconsole.system.setting.Setting;
import io.github.xxd763795151.fsconsole.system.setting.SettingsService;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;

/**
 * SIP 终端测试：呼叫指定注册终端并播放音频、顺序呼叫两个终端并桥接。
 * <p>
 * 执行前重新查询注册记录，按 Call-ID + Contact 精确定位终端，只拨该 Contact，不会呼叫分机的其他终端。
 * 命令经统一调度中心以 bgapi 提交；“命令已提交”不代表呼叫成功，进度与结果由 {@link SipTestTracker} 跟踪。
 */
@Service
public class SipTestService {

    private static final Pattern REQUEST_ID = Pattern.compile("^[A-Za-z0-9\\-]{8,64}$");
    private static final int DEFAULT_RING_TIMEOUT = 30;
    private static final int DEFAULT_MAX_DURATION = 300;
    private static final int MIN_RING_TIMEOUT = 5;
    private static final int MIN_DURATION = 10;

    private final EslCommandGateway gateway;
    private final SipTestTracker tracker;
    private final SipTestTaskMapper mapper;
    private final SettingsService settings;
    private final CommandAuthorizer authorizer;
    private final NodeRuntimeCache runtimeCache;
    /** 并发检查与登记在同一临界区内完成，避免并发提交突破上限。 */
    private final Object admission = new Object();

    public SipTestService(EslCommandGateway gateway, SipTestTracker tracker, SipTestTaskMapper mapper,
                          SettingsService settings, CommandAuthorizer authorizer, NodeRuntimeCache runtimeCache) {
        this.gateway = gateway;
        this.tracker = tracker;
        this.mapper = mapper;
        this.settings = settings;
        this.authorizer = authorizer;
        this.runtimeCache = runtimeCache;
    }

    /** 注册列表中的一条记录：节点 + Profile + 用户 + Call-ID + Contact 共同确定一个终端。 */
    public record TargetRef(Long nodeId, String profile, String user, String callId, String contact) {
    }

    public record PlaybackRequest(TargetRef target, String audio, Integer loops, Integer ringTimeoutSec,
                                  Integer maxDurationSec, String callerIdName, String callerIdNumber, String requestId) {
    }

    public record BridgeRequest(TargetRef a, TargetRef b, Integer ringTimeoutA, Integer ringTimeoutB,
                                Integer maxDurationSec, String callerIdName, String callerIdNumber, String requestId) {
    }

    private record Resolved(TargetRef ref, Registration registration, ContactTarget target) {
    }

    // ------------------------------------------------------------------ playback

    @Audited(value = "SIP_TEST_PLAYBACK", node = "#node.id()")
    public SipTestView playback(LoginUser user, NodeInfo node, PlaybackRequest req, boolean confirmed) {
        String requestId = requestId(req.requestId());
        SipTestView existing = existing(requestId);
        if (existing != null) {
            AuditContext.result("重复提交，返回已有任务 #" + existing.id());
            return existing;
        }
        int loops = range(req.loops(), 1, 1, settings.intValue(Setting.SIP_TEST_MAX_LOOPS), "播放次数");
        int ring = ringTimeout(req.ringTimeoutSec());
        int maxDuration = maxDuration(req.maxDurationSec());
        DialCommands.CallerId callerId = callerId(req.callerIdName(), req.callerIdNumber());
        AudioSource audio = AudioSource.parse(req.audio());
        if (audio.kind() == AudioSource.Kind.HTTP && !Boolean.TRUE.equals(httpAudioSupported(node.id()))) {
            throw BizException.badRequest("节点 " + node.name() + " 未加载 mod_http_cache（或尚未获取到模块列表），不支持远程音频地址");
        }
        Resolved a = resolve(node, req.target());
        AuditContext.target(describe(a));
        AuditContext.detail("音频 " + audio.masked() + " × " + loops + "，振铃超时 " + ring + "s，最大时长 " + maxDuration + "s");
        if (audio.kind() == AudioSource.Kind.LOCAL) {
            checkFileExists(node, audio);
        }
        authorizer.requireConfirmed(confirmed, node.name(),
                "呼叫 " + a.target().address() + "（" + a.ref().profile() + "/" + a.ref().user() + "）并播放 "
                        + audio.masked() + " × " + loops,
                RiskLevel.CHANGE, "将实际呼叫该终端，终端接听后播放音频；最大测试时长 " + maxDuration + " 秒");

        SipTestTaskEntity task = newTask(requestId, user, node, SipTestType.PLAYBACK, a, ring, maxDuration, callerId);
        task.setAudio(audio.masked());
        task.setLoops(loops);
        admit(task, a, null);
        DialCommands.Leg legA = new DialCommands.Leg(task.getUuidA(), a.target().dialString(), ring);
        String command = DialCommands.playback(task.getId(), legA, callerId, maxDuration, audio, loops);
        return submit(node, task, command);
    }

    // ------------------------------------------------------------------ bridge

    @Audited(value = "SIP_TEST_BRIDGE", node = "#node.id()")
    public SipTestView bridge(LoginUser user, NodeInfo node, BridgeRequest req, boolean confirmed) {
        String requestId = requestId(req.requestId());
        SipTestView existing = existing(requestId);
        if (existing != null) {
            AuditContext.result("重复提交，返回已有任务 #" + existing.id());
            return existing;
        }
        if (req.a() == null || req.b() == null) {
            throw BizException.badRequest("请指定 A、B 两端终端");
        }
        if (req.b().nodeId() == null || req.b().nodeId() != node.id()) {
            throw BizException.badRequest("本期仅支持同一 FreeSWITCH 节点下的两个终端（跨节点桥接需要节点间路由）");
        }
        int ringA = ringTimeout(req.ringTimeoutA());
        int ringB = ringTimeout(req.ringTimeoutB());
        int maxDuration = maxDuration(req.maxDurationSec());
        DialCommands.CallerId callerId = callerId(req.callerIdName(), req.callerIdNumber());
        Resolved a = resolve(node, req.a());
        Resolved b = resolve(node, req.b());
        if (a.ref().profile().equals(b.ref().profile()) && a.ref().callId().equals(b.ref().callId())
                || a.target().dialString().equals(b.target().dialString())) {
            throw BizException.badRequest("A、B 两端必须为不同的终端");
        }
        AuditContext.target(describe(a) + " ⇄ " + describe(b));
        AuditContext.detail("振铃超时 A " + ringA + "s / B " + ringB + "s，最大通话时长 " + maxDuration + "s");
        authorizer.requireConfirmed(confirmed, node.name(),
                "呼叫 A " + a.target().address() + "，接听后呼叫 B " + b.target().address() + " 并桥接",
                RiskLevel.CHANGE, "将依次实际呼叫两个终端并建立通话；最大通话时长 " + maxDuration + " 秒");

        SipTestTaskEntity task = newTask(requestId, user, node, SipTestType.BRIDGE, a, ringA, maxDuration, callerId);
        task.setBProfile(b.ref().profile());
        task.setBUser(b.ref().user());
        task.setBContact(b.ref().contact());
        task.setBCallId(b.ref().callId());
        task.setUuidB(UUID.randomUUID().toString());
        task.setRingTimeoutB(ringB);
        admit(task, a, b);
        DialCommands.Leg legA = new DialCommands.Leg(task.getUuidA(), a.target().dialString(), ringA);
        DialCommands.Leg legB = new DialCommands.Leg(task.getUuidB(), b.target().dialString(), ringB);
        String command = DialCommands.bridge(task.getId(), legA, legB, callerId, maxDuration);
        return submit(node, task, command);
    }

    // ------------------------------------------------------------------ stop / query

    @Audited(value = "SIP_TEST_STOP", node = "#node.id()", target = "'任务 #' + #id")
    public SipTestView stop(NodeInfo node, long id, boolean confirmed) {
        SipTestTaskEntity task = load(id);
        if (task.getNodeId() != node.id()) {
            throw BizException.notFound("任务不存在");
        }
        if (!tracker.isActive(id)) {
            throw BizException.conflict("测试已结束");
        }
        authorizer.requireConfirmed(confirmed, node.name(), "结束终端测试 #" + id, RiskLevel.CHANGE,
                "挂断本次测试创建的通话（不影响其他通话）");
        List<String> uuids = tracker.requestStop(id);
        AuditContext.result("已挂断 " + String.join(", ", uuids));
        return view(id);
    }

    public SipTestTaskEntity load(long id) {
        SipTestTaskEntity task = tracker.snapshot(id).orElseGet(() -> mapper.selectById(id));
        if (task == null) {
            throw BizException.notFound("任务不存在");
        }
        return task;
    }

    public SipTestView view(long id) {
        return SipTestView.of(load(id), tracker.isActive(id));
    }

    public record TaskQuery(long page, long size, Long nodeId, String profile, String callId, String user,
                            Boolean activeOnly) {
    }

    /**
     * @param nodeIds 可访问的节点，null 表示全部
     */
    public PageResult<SipTestView> list(TaskQuery q, Set<Long> nodeIds) {
        if (nodeIds != null && nodeIds.isEmpty()) {
            return new PageResult<>(0, q.page(), q.size(), List.of());
        }
        QueryWrapper<SipTestTaskEntity> w = Wrappers.<SipTestTaskEntity>query()
                .in(nodeIds != null, "node_id", nodeIds)
                .eq(q.nodeId() != null, "node_id", q.nodeId())
                .isNull(Boolean.TRUE.equals(q.activeOnly()), "result")
                .orderByDesc("id");
        boolean byProfile = StringUtils.hasText(q.profile());
        if (StringUtils.hasText(q.callId())) {
            w.and(x -> x.nested(y -> y.eq(byProfile, "a_profile", q.profile()).eq("a_call_id", q.callId()))
                    .or(y -> y.eq(byProfile, "b_profile", q.profile()).eq("b_call_id", q.callId())));
        } else if (StringUtils.hasText(q.user())) {
            w.and(x -> x.like("a_user", q.user()).or().like("b_user", q.user()));
        }
        Page<SipTestTaskEntity> page = mapper.selectPage(Page.of(q.page(), Math.min(q.size(), 100)), w);
        return PageResult.of(page, t -> {
            boolean active = tracker.isActive(t.getId());
            return SipTestView.of(active ? tracker.snapshot(t.getId()).orElse(t) : t, active);
        });
    }

    /** 测试参数默认值与上限，以及节点是否支持远程音频。 */
    public Map<String, Object> options(NodeInfo node) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("nodeId", node.id());
        m.put("nodeName", node.name());
        m.put("httpAudio", httpAudioSupported(node.id()));
        m.put("maxLoops", settings.intValue(Setting.SIP_TEST_MAX_LOOPS));
        m.put("defaultRingTimeoutSec", Math.min(DEFAULT_RING_TIMEOUT, settings.intValue(Setting.SIP_TEST_MAX_RING_TIMEOUT_SEC)));
        m.put("maxRingTimeoutSec", settings.intValue(Setting.SIP_TEST_MAX_RING_TIMEOUT_SEC));
        m.put("defaultMaxDurationSec", Math.min(DEFAULT_MAX_DURATION, settings.intValue(Setting.SIP_TEST_MAX_DURATION_SEC)));
        m.put("maxDurationSec", settings.intValue(Setting.SIP_TEST_MAX_DURATION_SEC));
        m.put("callerIdName", settings.string(Setting.SIP_TEST_CALLER_ID_NAME));
        m.put("callerIdNumber", settings.string(Setting.SIP_TEST_CALLER_ID_NUMBER));
        return m;
    }

    // ------------------------------------------------------------------ internals

    /**
     * 重新查询注册记录并精确匹配 Call-ID 与 Contact。记录已过期或已变化时拒绝执行，提示刷新。
     */
    private Resolved resolve(NodeInfo node, TargetRef ref) {
        if (ref == null) {
            throw BizException.badRequest("请指定目标终端");
        }
        if (ref.nodeId() == null || ref.nodeId() != node.id()) {
            throw BizException.badRequest("目标终端不属于该节点");
        }
        Validators.identifier(ref.profile(), "Profile");
        Validators.require(Validators.SIP_TOKEN, ref.user(), "用户");
        if (!StringUtils.hasText(ref.callId()) || !StringUtils.hasText(ref.contact())) {
            throw BizException.badRequest("目标终端缺少 Call-ID 或 Contact，无法准确定位");
        }
        if (!node.enabled()) {
            throw BizException.badRequest("节点已禁用");
        }
        // FreeSWITCH 的 reg 过滤串只与 contact 列做包含匹配（contact like '%x%'），不匹配 user@realm，
        // 因此用用户部分过滤；Contact 的用户部分与注册用户不同时退回查询整个 Profile
        int at = ref.user().indexOf('@');
        String userPart = at > 0 ? ref.user().substring(0, at) : ref.user();
        Registration reg = findRegistration(node, ref, userPart);
        if (reg == null) {
            reg = findRegistration(node, ref, null);
        }
        if (reg == null) {
            throw BizException.conflict("注册记录已失效或已变化（终端可能已注销或重新注册），请刷新注册列表后重试");
        }
        ContactTarget target = ContactTarget.parse(ref.profile(), reg.contact(), reg.status(), reg.networkIp(),
                reg.networkPort());
        return new Resolved(ref, reg, target);
    }

    /** 按 Call-ID + Contact 精确匹配；search 为 null 时查询整个 Profile。 */
    private Registration findRegistration(NodeInfo node, TargetRef ref, String search) {
        String cmd = "sofia xmlstatus profile " + ref.profile() + " reg" + (search == null ? "" : " " + search);
        CommandResult r = gateway.executeSync(CommandRequest.api(node.id(), cmd).heavy().build());
        if (!r.ok() || r.text().startsWith("Invalid")) {
            throw new BizException(HttpStatus.CONFLICT, "查询注册记录失败（Profile 不存在或 Sofia 不可用）: " + r.text());
        }
        if (r.truncated()) {
            throw new BizException(HttpStatus.CONFLICT, "注册记录过多，查询结果被截断，无法确认目标终端");
        }
        try {
            return SofiaParser.registrations(ref.profile(), r.body()).stream()
                    .filter(x -> ref.callId().equals(x.callId()) && ref.contact().equals(x.contact()))
                    .findFirst()
                    .orElse(null);
        } catch (IllegalArgumentException e) {
            throw new BizException(HttpStatus.BAD_GATEWAY, "注册记录无法解析: " + e.getMessage());
        }
    }

    private void checkFileExists(NodeInfo node, AudioSource audio) {
        CommandResult r = gateway.executeSync(CommandRequest.api(node.id(), "file_exists " + audio.value()).build());
        // 旧版本没有 file_exists 命令（-ERR），此时跳过预检，由实际播放结果判断
        if (r.ok() && "false".equalsIgnoreCase(r.text())) {
            throw BizException.badRequest("节点 " + node.name() + " 主机上不存在该文件：" + audio.value()
                    + "（请填写 FreeSWITCH 主机上的路径，而不是浏览器或平台服务器上的路径）");
        }
    }

    private SipTestTaskEntity newTask(String requestId, LoginUser user, NodeInfo node, SipTestType type, Resolved a,
                                      int ringA, int maxDuration, DialCommands.CallerId callerId) {
        LocalDateTime now = LocalDateTime.now();
        SipTestTaskEntity t = new SipTestTaskEntity();
        t.setRequestId(requestId);
        t.setTestType(type.name());
        t.setPhase(SipTestPhase.SUBMITTED.name());
        t.setUnconfirmed(false);
        t.setCancelRequested(false);
        t.setUserId(user.getId());
        t.setUsername(user.getUsername());
        t.setNodeId(node.id());
        t.setNodeName(node.name());
        t.setAProfile(a.ref().profile());
        t.setAUser(a.ref().user());
        t.setAContact(a.ref().contact());
        t.setACallId(a.ref().callId());
        t.setUuidA(UUID.randomUUID().toString());
        t.setRingTimeoutA(ringA);
        t.setMaxDurationSec(maxDuration);
        t.setCallerIdName(callerId.name());
        t.setCallerIdNumber(callerId.number());
        t.setADetail("呼叫中");
        t.setStartedAt(now);
        t.setUpdatedAt(now);
        return t;
    }

    /** 并发与重复检查后入库并登记跟踪。 */
    private void admit(SipTestTaskEntity task, Resolved a, Resolved b) {
        long nodeId = task.getNodeId();
        synchronized (admission) {
            if (tracker.hasActiveFor(nodeId, a.ref().profile(), a.ref().callId())
                    || b != null && tracker.hasActiveFor(nodeId, b.ref().profile(), b.ref().callId())) {
                throw BizException.conflict("该终端已有进行中的测试，请等待结束或先结束该测试");
            }
            if (tracker.activeCount(nodeId) >= settings.intValue(Setting.SIP_TEST_NODE_CONCURRENCY)) {
                throw new BizException(HttpStatus.TOO_MANY_REQUESTS, "该节点同时进行的测试已达上限（系统设置 → SIP 终端测试）");
            }
            if (tracker.activeCount() >= settings.intValue(Setting.SIP_TEST_GLOBAL_CONCURRENCY)) {
                throw new BizException(HttpStatus.TOO_MANY_REQUESTS, "平台同时进行的测试已达上限（系统设置 → SIP 终端测试）");
            }
            try {
                mapper.insert(task);
            } catch (DuplicateKeyException e) {
                throw BizException.conflict("重复提交，请在测试列表中查看已有任务");
            }
            tracker.register(task);
        }
    }

    private SipTestView submit(NodeInfo node, SipTestTaskEntity task, String command) {
        long id = task.getId();
        try {
            tracker.prepareEvents(id);
        } catch (BizException e) {
            tracker.submitFailed(id, e.getMessage());
            throw e;
        }
        CommandResult r;
        try {
            r = gateway.executeSync(CommandRequest.bgapi(node.id(), command).build());
        } catch (BizException e) {
            tracker.submitFailed(id, e.getMessage());
            throw e;
        }
        gateway.invalidate(node.id(), "show channels", "show detailed_channels", "show calls");
        if (!r.ok()) {
            tracker.submitFailed(id, r.text());
            throw new BizException(HttpStatus.UNPROCESSABLE_ENTITY, "FreeSWITCH 拒绝了测试呼叫命令: " + r.text());
        }
        tracker.submitted(id, r.jobUuid());
        AuditContext.result("任务 #" + id + " 已提交 A=" + task.getUuidA() + (task.getUuidB() == null ? "" : " B=" + task.getUuidB()));
        return view(id);
    }

    private SipTestView existing(String requestId) {
        SipTestTaskEntity t = mapper.selectOne(Wrappers.<SipTestTaskEntity>query().eq("request_id", requestId));
        return t == null ? null : view(t.getId());
    }

    private DialCommands.CallerId callerId(String name, String number) {
        String n = StringUtils.hasText(name) ? name.trim() : settings.string(Setting.SIP_TEST_CALLER_ID_NAME);
        String num = StringUtils.hasText(number) ? number.trim() : settings.string(Setting.SIP_TEST_CALLER_ID_NUMBER);
        Validators.require(Validators.CALLER_ID_NAME, n, "主叫名称（不能包含空格、逗号、引号等字符）");
        Validators.require(Validators.CALLER_ID_NUMBER, num, "主叫号码");
        return new DialCommands.CallerId(n, num);
    }

    private int ringTimeout(Integer value) {
        int max = settings.intValue(Setting.SIP_TEST_MAX_RING_TIMEOUT_SEC);
        return range(value, Math.min(DEFAULT_RING_TIMEOUT, max), MIN_RING_TIMEOUT, max, "振铃超时(秒)");
    }

    private int maxDuration(Integer value) {
        int max = settings.intValue(Setting.SIP_TEST_MAX_DURATION_SEC);
        return range(value, Math.min(DEFAULT_MAX_DURATION, max), MIN_DURATION, max, "最大测试时长(秒)");
    }

    private static int range(Integer value, int defaultValue, int min, int max, String field) {
        int v = value == null ? defaultValue : value;
        if (v < min || v > max) {
            throw BizException.badRequest(field + " 取值范围为 " + min + " ~ " + max);
        }
        return v;
    }

    private static String requestId(String value) {
        return Validators.require(REQUEST_ID, value, "requestId");
    }

    /** null 表示尚未获取到节点模块列表。 */
    private Boolean httpAudioSupported(long nodeId) {
        List<String> modules = runtimeCache.snapshot(nodeId).modules();
        return modules == null ? null : modules.contains("mod_http_cache");
    }

    private static String describe(Resolved r) {
        return r.ref().profile() + "/" + r.ref().user() + " " + r.target().address();
    }
}
