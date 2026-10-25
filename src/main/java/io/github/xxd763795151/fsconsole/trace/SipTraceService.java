package io.github.xxd763795151.fsconsole.trace;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.github.xxd763795151.fsconsole.collector.Capability;
import io.github.xxd763795151.fsconsole.collector.CapabilityService;
import io.github.xxd763795151.fsconsole.collector.NodeRuntimeCache;
import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.MaskUtils;
import io.github.xxd763795151.fsconsole.common.PageResult;
import io.github.xxd763795151.fsconsole.common.Validators;
import io.github.xxd763795151.fsconsole.esl.CommandAuthorizer;
import io.github.xxd763795151.fsconsole.esl.CommandRequest;
import io.github.xxd763795151.fsconsole.esl.CommandResult;
import io.github.xxd763795151.fsconsole.esl.EslCommandGateway;
import io.github.xxd763795151.fsconsole.esl.NodeConnectionManager;
import io.github.xxd763795151.fsconsole.esl.NodeStateChangedEvent;
import io.github.xxd763795151.fsconsole.esl.parser.SofiaParser.ProfileSummary;
import io.github.xxd763795151.fsconsole.log.LogHub;
import io.github.xxd763795151.fsconsole.node.dto.NodeChangedEvent;
import io.github.xxd763795151.fsconsole.node.dto.NodeInfo;
import io.github.xxd763795151.fsconsole.node.service.NodeDirectory;
import io.github.xxd763795151.fsconsole.security.LoginUser;
import io.github.xxd763795151.fsconsole.sip.SipControlService;
import io.github.xxd763795151.fsconsole.system.audit.AuditContext;
import io.github.xxd763795151.fsconsole.system.audit.AuditService;
import io.github.xxd763795151.fsconsole.system.audit.Audited;
import io.github.xxd763795151.fsconsole.system.setting.Setting;
import io.github.xxd763795151.fsconsole.system.setting.SettingsService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;

/**
 * SIP Trace：按 节点 + Profile 开启 sofia siptrace，经一条 DEBUG 日志连接捕获 SIP 消息（只在内存中保留）。
 * <ul>
 *   <li>托管模式：同一 节点 + Profile 的托管会话共享一次开启（引用计数），第一个会话下发 siptrace on（需二次确认），
 *       最后一个会话结束时由平台下发 siptrace off；平台只关闭自己开启的跟踪；</li>
 *   <li>仅捕获模式：用户声明 siptrace 已在平台外开启，平台只捕获，不下发开关；与托管模式在同一 节点 + Profile 互斥；</li>
 *   <li>会话有租约（页面打开期间自动续期），租约到期或达到最长时长自动结束，避免跟踪遗留；</li>
 *   <li>开关归属持久化：关闭失败或节点离线时记为待关闭，连接恢复与平台重启后补发；节点重连时对进行中的托管会话补发 on。</li>
 * </ul>
 * FreeSWITCH 没有只读命令可查询 siptrace 状态，且跟踪输出不含 Profile，同节点多个 Profile 的消息混合，
 * 消息所属 Profile 为推断。核心日志级别低于 DEBUG 时跟踪输出不会送达，平台只提示、不修改日志级别。
 */
@Service
public class SipTraceService implements SipTraceCapture.Listener {

    private static final Logger log = LoggerFactory.getLogger(SipTraceService.class);
    static final int MAX_OFF_ATTEMPTS = 5;
    private static final Duration RELEASE_GRACE = Duration.ofSeconds(15);
    private static final Duration SHUTDOWN_BUDGET = Duration.ofSeconds(5);
    private static final int DEBUG_LEVEL = 7;
    private static final int MAX_CALLS = 500;

    public enum Mode { MANAGED, CAPTURE_ONLY }

    public enum Status { ACTIVE, ENDED, FAILED }

    /**
     * 会话结束后平台对 siptrace 开关的责任：NOT_OWNER 无需由本会话关闭（仅捕获、仍有其他托管会话或已被新会话接管）；
     * PENDING 待关闭；DONE 已关闭；FAILED 多次关闭失败，需人工重试或确认；ABANDONED 节点已删除，无法关闭。
     */
    public enum OffStatus { NOT_OWNER, PENDING, DONE, FAILED, ABANDONED }

    private final SipTraceSessionMapper mapper;
    private final NodeConnectionManager connections;
    private final EslCommandGateway gateway;
    private final CommandAuthorizer authorizer;
    private final CapabilityService capabilities;
    private final NodeRuntimeCache runtimeCache;
    private final NodeDirectory directory;
    private final SettingsService settings;
    private final AuditService auditService;
    private final LogHub logHub;
    private final Clock clock;

    /** 内存中的会话（进行中与结束后保留期内的）。 */
    private final Map<Long, Live> sessions = new ConcurrentHashMap<>();
    private final Map<Long, SipTraceCapture> captures = new ConcurrentHashMap<>();
    /** 同一 节点 + Profile 的开关操作串行执行，避免开启与关闭交错。 */
    private final Map<String, Object> groupLocks = new ConcurrentHashMap<>();
    private final Object admission = new Object();
    /** 后台工作（到期结束、补发关闭、重连补发开启）在单线程执行，不占用公共调度线程。 */
    private final ExecutorService worker = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("sip-trace-worker").daemon(true).factory());
    private final AtomicBoolean sweepQueued = new AtomicBoolean();
    private volatile Instant lastOffScan = Instant.EPOCH;
    private volatile boolean shuttingDown;

    public SipTraceService(SipTraceSessionMapper mapper, NodeConnectionManager connections, EslCommandGateway gateway,
                           CommandAuthorizer authorizer, CapabilityService capabilities, NodeRuntimeCache runtimeCache,
                           NodeDirectory directory, SettingsService settings, AuditService auditService, LogHub logHub,
                           Clock clock) {
        this.mapper = mapper;
        this.connections = connections;
        this.gateway = gateway;
        this.authorizer = authorizer;
        this.capabilities = capabilities;
        this.runtimeCache = runtimeCache;
        this.directory = directory;
        this.settings = settings;
        this.auditService = auditService;
        this.logHub = logHub;
        this.clock = clock;
    }

    public record StartRequest(String profile, Mode mode, String requestId, Integer leaseMin, boolean confirmed) {
    }

    /**
     * @param live             消息仍在内存中，可查看
     * @param captureConnected 捕获连接当前是否就绪
     */
    public record SessionView(long id, long nodeId, String nodeName, String profile, String mode, String status,
                              boolean active, boolean live, boolean turnedOn, String offStatus, int offAttempts,
                              String offError, LocalDateTime offAt, Long userId, String username,
                              LocalDateTime startedAt, LocalDateTime leaseUntil, LocalDateTime maxUntil,
                              LocalDateTime endedAt, String endReason, String stoppedBy, long capturedCount,
                              long droppedCount, boolean incomplete, boolean captureConnected, List<String> notes) {
    }

    /**
     * @param nextSeq       下次轮询使用的 afterSeq
     * @param evictedBefore 会话早期的消息已被缓冲淘汰
     */
    public record MessagePage(SessionView session, List<SipMessage> messages, long nextSeq, boolean evictedBefore) {
    }

    public record CallSummary(String callId, String method, int messages, Instant firstAt, Instant lastAt,
                              Integer lastStatus, String from, String to, boolean incomplete) {
    }

    /**
     * @param platformOn 平台托管的跟踪正在进行（有托管会话）
     * @param offPending 平台开启的跟踪尚未确认关闭（待关闭或关闭失败）
     */
    public record ProfileStatus(String name, boolean running, int managedSessions, int captureSessions,
                                boolean platformOn, boolean offPending) {
    }

    /**
     * @param coreLevelOk 核心日志级别是否不低于 DEBUG；无法查询时为 null
     */
    public record NodeStatus(long nodeId, String nodeName, boolean online, String coreLogLevel, Integer coreLogLevelNum,
                             Boolean coreLevelOk, boolean captureOpen, boolean captureConnected, int bufferedMessages,
                             int activeNodes, int maxNodes, int activeOnNode, int maxSessionsPerNode,
                             List<ProfileStatus> profiles, List<String> notes) {
    }

    /** 内存中的会话状态。实体字段在会话所属 Profile 的分组锁内修改；统计计数无锁更新（日志线程调用）。 */
    private final class Live {
        final SipTraceSessionEntity e;
        final long id;
        final long nodeId;
        final String profile;
        final Mode mode;
        final long firstSeq;
        final Instant maxUntil;
        volatile boolean active = true;
        volatile long lastSeq = Long.MAX_VALUE;
        volatile Instant leaseUntil;
        volatile Instant endedAt;
        volatile boolean incomplete;
        final AtomicLong captured = new AtomicLong();
        final AtomicLong dropped = new AtomicLong();
        final List<String> notes = new CopyOnWriteArrayList<>();

        Live(SipTraceSessionEntity e, long firstSeq) {
            this.e = e;
            this.id = e.getId();
            this.nodeId = e.getNodeId();
            this.profile = e.getProfile();
            this.mode = Mode.valueOf(e.getMode());
            this.firstSeq = firstSeq;
            this.leaseUntil = instant(e.getLeaseUntil());
            this.maxUntil = instant(e.getMaxUntil());
        }

        void note(String text) {
            if (notes.size() < 20) {
                ((CopyOnWriteArrayList<String>) notes).addIfAbsent(text);
            }
        }
    }

    // ------------------------------------------------------------------ start

    @Audited(value = "SIP_TRACE_START", node = "#node.id()", target = "#req.profile()", detail = "#req.mode()?.name()")
    public SessionView start(LoginUser user, NodeInfo node, StartRequest req) {
        String profile = Validators.identifier(req.profile(), "Profile");
        Mode mode = req.mode() == null ? Mode.MANAGED : req.mode();
        String requestId = Validators.requestId(req.requestId());
        SipTraceSessionEntity existing = mapper.selectOne(Wrappers.<SipTraceSessionEntity>lambdaQuery()
                .eq(SipTraceSessionEntity::getRequestId, requestId));
        if (existing != null) {
            if (!Objects.equals(existing.getUserId(), user.getId())) {
                throw BizException.conflict("请求标识冲突，请刷新后重试");
            }
            AuditContext.result("重复提交，返回已有会话 #" + existing.getId());
            return view(existing);
        }
        capabilities.requireNotUnsupported(node, Capability.SIP_TRACE);
        if (!connections.isOnline(node.id())) {
            throw new BizException(HttpStatus.SERVICE_UNAVAILABLE, "节点 " + node.name() + " 当前不在线");
        }
        List<ProfileSummary> running = runtimeCache.profiles(node.id());
        if (mode == Mode.MANAGED && !running.isEmpty() && running.stream().noneMatch(p -> p.name().equals(profile))) {
            throw BizException.conflict("Profile " + profile + " 当前未运行，无法开启 SIP Trace");
        }
        int maxMin = settings.intValue(Setting.SIP_TRACE_MAX_SESSION_MIN);
        int leaseMin = clamp(req.leaseMin() == null ? settings.intValue(Setting.SIP_TRACE_DEFAULT_LEASE_MIN) : req.leaseMin(),
                1, maxMin);
        String onCmd = command(profile, true);

        Live s;
        SipTraceCapture capture;
        boolean needOn;
        synchronized (groupLock(node.id(), profile)) {
            List<Live> group = activeIn(node.id(), profile);
            if (group.stream().anyMatch(x -> x.mode != mode)) {
                throw BizException.conflict(mode == Mode.MANAGED
                        ? "该 Profile 已有仅捕获模式的会话（声明 siptrace 由平台外开启），平台不能同时托管开关"
                        : "该 Profile 已有托管模式的会话，结束时平台会关闭 siptrace，不能同时以仅捕获模式开始");
            }
            needOn = mode == Mode.MANAGED && group.isEmpty();
            if (needOn) {
                // 需要实际下发 siptrace on 时才做命令授权与二次确认；加入已开启的托管会话不改变节点状态
                authorizer.authorizeOperation(user, onCmd, node.name(), req.confirmed());
            }
            synchronized (admission) {
                long onNode = sessions.values().stream().filter(x -> x.active && x.nodeId == node.id()).count();
                if (onNode >= settings.intValue(Setting.SIP_TRACE_MAX_SESSIONS_PER_NODE)) {
                    throw new BizException(HttpStatus.TOO_MANY_REQUESTS, "节点 " + node.name() + " 同时进行的 SIP Trace 会话已达上限");
                }
                Set<Long> activeNodes = activeNodeIds();
                int maxNodes = settings.intValue(Setting.SIP_TRACE_MAX_NODES);
                if (!activeNodes.contains(node.id()) && activeNodes.size() >= maxNodes) {
                    throw new BizException(HttpStatus.TOO_MANY_REQUESTS, "同时开启 SIP Trace 的节点数已达上限（" + maxNodes
                            + "），请先结束其他节点上的会话");
                }
                LocalDateTime now = LocalDateTime.now(clock);
                SipTraceSessionEntity e = new SipTraceSessionEntity();
                e.setRequestId(requestId);
                e.setNodeId(node.id());
                e.setNodeName(node.name());
                e.setProfile(profile);
                e.setMode(mode.name());
                e.setStatus(Status.ACTIVE.name());
                e.setTurnedOn(false);
                e.setOffAttempts(0);
                e.setUserId(user.getId());
                e.setUsername(user.getUsername());
                e.setStartedAt(now);
                e.setMaxUntil(now.plusMinutes(maxMin));
                e.setLeaseUntil(min(now.plusMinutes(leaseMin), e.getMaxUntil()));
                e.setCapturedCount(0);
                e.setDroppedCount(0);
                e.setUpdatedAt(now);
                // 先持久化会话（开关归属），写库失败则不下发 siptrace on
                mapper.insert(e);
                capture = captures.computeIfAbsent(node.id(), this::newCapture);
                capture.ensureOpen();
                s = new Live(e, capture.currentSeq());
                sessions.put(s.id, s);
            }
            refreshContext(node.id());
            if (!awaitConnected(capture, Duration.ofSeconds(3))) {
                s.incomplete = true;
                s.note("SIP Trace 日志连接尚未就绪，开始阶段的消息可能缺失");
            }
            LogHub.CoreLevel core = logHub.coreLevel(node.id());
            if (core != null && core.level() < DEBUG_LEVEL) {
                s.note("FreeSWITCH 核心日志级别为 " + core.name() + "，低于 DEBUG，siptrace 输出不会送达平台（平台不修改日志级别）");
            }
            if (needOn) {
                handOverPendingOffs(node.id(), profile);
                CommandResult r;
                try {
                    r = exec(node.id(), onCmd, controlTimeout());
                } catch (RuntimeException ex) {
                    // 本地等待失败不代表远端未执行：按“可能已开启”处理，安排补发关闭
                    failStart(s, "开启 siptrace 结果未知: " + ex.getMessage(), OffStatus.PENDING);
                    throw ex;
                }
                if (SipControlService.failed(r)) {
                    String text = MaskUtils.maskAuth(r.text());
                    failStart(s, "开启 siptrace 失败: " + text, OffStatus.NOT_OWNER);
                    throw new BizException(HttpStatus.UNPROCESSABLE_ENTITY, "FreeSWITCH 返回错误: " + text);
                }
                s.e.setTurnedOn(true);
                persist(s.e);
                s.note("平台已开启该 Profile 的 siptrace，最后一个托管会话结束时自动关闭");
            } else if (mode == Mode.MANAGED) {
                s.note("加入同一 Profile 已开启的托管跟踪（未重复下发开启命令）");
            } else {
                s.note("仅捕获：平台不下发 siptrace 开关；如 siptrace 实际未开启，将捕获不到消息");
            }
        }
        AuditContext.target(profile + " #" + s.id);
        AuditContext.result((needOn ? "已开启 siptrace" : mode == Mode.MANAGED ? "加入已开启的托管跟踪" : "仅捕获")
                + "，租约 " + leaseMin + " 分钟");
        return view(s);
    }

    /** 开启失败：会话结束；offStatus 为 PENDING 时安排补发关闭。调用方持有分组锁。 */
    private void failStart(Live s, String reason, OffStatus off) {
        s.active = false;
        s.endedAt = Instant.now(clock);
        s.lastSeq = seqOf(s.nodeId);
        SipTraceSessionEntity e = s.e;
        e.setStatus(Status.FAILED.name());
        e.setEndedAt(LocalDateTime.now(clock));
        e.setEndReason(MaskUtils.truncate(reason, 500));
        e.setOffStatus(off.name());
        persist(e);
        afterSessionsChanged(s.nodeId);
        if (off == OffStatus.PENDING) {
            submit(() -> attemptOffById(e.getId()));
        }
    }

    private SipTraceCapture newCapture(long nodeId) {
        return new SipTraceCapture(nodeId, connections, new SipTraceCapture.Settings(
                () -> settings.intValue(Setting.SIP_TRACE_BUFFER_MESSAGES),
                () -> settings.intValue(Setting.SIP_TRACE_MAX_MESSAGE_CHARS),
                () -> settings.intValue(Setting.SIP_TRACE_MAX_PER_SEC),
                () -> settings.bool(Setting.LOG_MASK_PHONE)), this);
    }

    private static boolean awaitConnected(SipTraceCapture capture, Duration timeout) {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!capture.connected() && System.nanoTime() < deadline) {
            try {
                Thread.sleep(50);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
        return capture.connected();
    }

    /** 同一 Profile 遗留的待关闭记录由新的托管会话接管（新会话结束时统一关闭）。调用方持有分组锁。 */
    private void handOverPendingOffs(long nodeId, String profile) {
        for (SipTraceSessionEntity e : mapper.selectList(Wrappers.<SipTraceSessionEntity>lambdaQuery()
                .eq(SipTraceSessionEntity::getNodeId, nodeId).eq(SipTraceSessionEntity::getProfile, profile)
                .in(SipTraceSessionEntity::getOffStatus, OffStatus.PENDING.name(), OffStatus.FAILED.name()))) {
            SipTraceSessionEntity target = entityOf(e);
            target.setOffStatus(OffStatus.NOT_OWNER.name());
            target.setOffError("已由新的托管会话接管，关闭由其负责");
            persist(target);
        }
    }

    // ------------------------------------------------------------------ renew / stop / retry

    /** 续期（页面打开期间定时调用）；不超过会话最长时长。 */
    public SessionView renew(long id, Integer minutes) {
        Live s = requireActive(id);
        int lease = clamp(minutes == null ? settings.intValue(Setting.SIP_TRACE_DEFAULT_LEASE_MIN) : minutes, 1,
                settings.intValue(Setting.SIP_TRACE_MAX_SESSION_MIN));
        synchronized (groupLock(s.nodeId, s.profile)) {
            if (!s.active) {
                throw BizException.conflict("会话已结束");
            }
            LocalDateTime until = min(LocalDateTime.now(clock).plusMinutes(lease), s.e.getMaxUntil());
            s.e.setLeaseUntil(until);
            s.leaseUntil = instant(until);
            persist(s.e);
        }
        return view(s);
    }

    @Audited(value = "SIP_TRACE_STOP", target = "'#' + #id")
    public SessionView stop(LoginUser user, long id) {
        Live s = requireActive(id);
        end(s, "手动停止", user.getUsername(), true);
        AuditContext.target(s.profile + " #" + id);
        AuditContext.result(offDescription(s.e));
        return view(s);
    }

    /** 对待关闭 / 关闭失败的会话立即补发 siptrace off（需二次确认）。 */
    @Audited(value = "SIP_TRACE_OFF_RETRY", target = "'#' + #id")
    public SessionView retryOff(LoginUser user, NodeInfo node, long id, boolean confirmed) {
        SipTraceSessionEntity e = entityOf(load(id));
        if (!OffStatus.PENDING.name().equals(e.getOffStatus()) && !OffStatus.FAILED.name().equals(e.getOffStatus())) {
            throw BizException.conflict("该会话没有待关闭的跟踪");
        }
        if (!connections.isOnline(e.getNodeId())) {
            throw new BizException(HttpStatus.SERVICE_UNAVAILABLE, "节点当前不在线，连接恢复后平台会自动补发关闭");
        }
        authorizer.authorizeOperation(user, command(e.getProfile(), false), node.name(), confirmed);
        synchronized (groupLock(e.getNodeId(), e.getProfile())) {
            if (activeIn(e.getNodeId(), e.getProfile()).stream().anyMatch(x -> x.mode == Mode.MANAGED)) {
                throw BizException.conflict("该 Profile 有进行中的托管会话，结束后平台会自动关闭");
            }
            e.setOffStatus(OffStatus.PENDING.name());
            attemptOff(e);
        }
        AuditContext.target(e.getProfile() + " #" + id);
        AuditContext.result(offDescription(e));
        return view(e);
    }

    /** 结束会话；托管会话中最后一个结束时负责关闭 siptrace。 */
    private void end(Live s, String reason, String stoppedBy, boolean offNow) {
        boolean pending;
        synchronized (groupLock(s.nodeId, s.profile)) {
            if (!s.active) {
                return;
            }
            s.active = false;
            s.endedAt = Instant.now(clock);
            s.lastSeq = seqOf(s.nodeId);
            SipTraceSessionEntity e = s.e;
            e.setStatus(Status.ENDED.name());
            e.setEndedAt(LocalDateTime.now(clock));
            e.setEndReason(MaskUtils.truncate(reason, 500));
            e.setStoppedBy(stoppedBy);
            e.setCapturedCount((int) Math.min(Integer.MAX_VALUE, s.captured.get()));
            e.setDroppedCount((int) Math.min(Integer.MAX_VALUE, s.dropped.get()));
            if (s.mode == Mode.MANAGED) {
                boolean others = activeIn(s.nodeId, s.profile).stream().anyMatch(x -> x.mode == Mode.MANAGED);
                e.setOffStatus((others ? OffStatus.NOT_OWNER : OffStatus.PENDING).name());
                if (others) {
                    e.setOffError("仍有其他托管会话在使用，关闭由最后结束的会话负责");
                }
            } else {
                e.setOffStatus(OffStatus.NOT_OWNER.name());
            }
            persist(e);
            pending = OffStatus.PENDING.name().equals(e.getOffStatus());
            if (pending && offNow) {
                attemptOff(e);
            }
        }
        if (pending && !offNow) {
            submit(() -> attemptOffById(s.id));
        }
        afterSessionsChanged(s.nodeId);
    }

    /** 尝试关闭平台开启的 siptrace。调用方持有该 节点 + Profile 的分组锁。 */
    private void attemptOff(SipTraceSessionEntity e) {
        if (!OffStatus.PENDING.name().equals(e.getOffStatus())) {
            return;
        }
        long nodeId = e.getNodeId();
        if (activeIn(nodeId, e.getProfile()).stream().anyMatch(x -> x.mode == Mode.MANAGED)) {
            e.setOffStatus(OffStatus.NOT_OWNER.name());
            e.setOffError("已由新的托管会话接管，关闭由其负责");
            persist(e);
            return;
        }
        if (directory.find(nodeId).isEmpty()) {
            e.setOffStatus(OffStatus.ABANDONED.name());
            e.setOffError("节点已删除，无法补发关闭");
            persist(e);
            return;
        }
        if (!connections.isOnline(nodeId)) {
            String waiting = "节点当前不在线，连接恢复后补发关闭";
            if (!waiting.equals(e.getOffError())) {
                e.setOffError(waiting);
                persist(e);
            }
            return;
        }
        String cmd = command(e.getProfile(), false);
        long start = System.nanoTime();
        boolean ok;
        String result;
        try {
            CommandResult r = exec(nodeId, cmd, shuttingDown ? Duration.ofSeconds(3) : controlTimeout());
            result = MaskUtils.maskAuth(r.text());
            if (r.ok() && r.text().startsWith("Invalid Profile")) {
                // Profile 已停止或不存在：跟踪状态随 Profile 一起结束
                ok = true;
                result = "Profile 未运行，跟踪已随之结束（" + result + "）";
            } else {
                ok = !SipControlService.failed(r);
            }
        } catch (RuntimeException ex) {
            ok = false;
            result = ex.getMessage();
        }
        int attempts = (e.getOffAttempts() == null ? 0 : e.getOffAttempts()) + 1;
        e.setOffAttempts(attempts);
        if (ok) {
            e.setOffStatus(OffStatus.DONE.name());
            e.setOffAt(LocalDateTime.now(clock));
            e.setOffError(null);
        } else {
            e.setOffStatus((attempts >= MAX_OFF_ATTEMPTS ? OffStatus.FAILED : OffStatus.PENDING).name());
            e.setOffError(MaskUtils.truncate(result, 500));
        }
        persist(e);
        auditService.recordFor(e.getUserId(), e.getUsername(), "SIP_TRACE_OFF", nodeId, e.getProfile() + " #" + e.getId(),
                cmd, ok, MaskUtils.truncate(result, 200), (System.nanoTime() - start) / 1_000_000);
        if (!ok) {
            log.warn("节点 {} Profile {} 关闭 siptrace 失败（第 {} 次）: {}", nodeId, e.getProfile(), attempts, result);
        }
    }

    private void attemptOffById(long id) {
        SipTraceSessionEntity row = mapper.selectById(id);
        if (row == null) {
            return;
        }
        SipTraceSessionEntity e = entityOf(row);
        synchronized (groupLock(e.getNodeId(), e.getProfile())) {
            attemptOff(e);
        }
    }

    // ------------------------------------------------------------------ queries

    public PageResult<SessionView> list(long page, long size, Long nodeId, Boolean active, Set<Long> accessible) {
        LambdaQueryWrapper<SipTraceSessionEntity> w = Wrappers.<SipTraceSessionEntity>lambdaQuery()
                .eq(nodeId != null, SipTraceSessionEntity::getNodeId, nodeId)
                .eq(Boolean.TRUE.equals(active), SipTraceSessionEntity::getStatus, Status.ACTIVE.name())
                .ne(Boolean.FALSE.equals(active), SipTraceSessionEntity::getStatus, Status.ACTIVE.name())
                .orderByDesc(SipTraceSessionEntity::getId);
        if (accessible != null) {
            if (accessible.isEmpty()) {
                return new PageResult<>(0, page, size, List.of());
            }
            w.in(SipTraceSessionEntity::getNodeId, accessible);
        }
        return PageResult.of(mapper.selectPage(Page.of(page, Math.min(size, 100)), w), this::view);
    }

    public SessionView get(long id) {
        return view(load(id));
    }

    public long nodeOf(long id) {
        Live s = sessions.get(id);
        return s != null ? s.nodeId : load(id).getNodeId();
    }

    public MessagePage messages(long id, long afterSeq, String callId, String keyword, int limit) {
        SipTraceSessionEntity row = load(id);
        Live s = sessions.get(id);
        SipTraceCapture cap = s == null ? null : captures.get(s.nodeId);
        if (cap == null) {
            return new MessagePage(view(row), List.of(), afterSeq, false);
        }
        long from = Math.max(afterSeq, s.firstSeq);
        long to = s.lastSeq;
        int n = Math.max(1, Math.min(limit, 500));
        List<SipMessage> list = cap.messages(from, filter(s, to, callId, keyword), n);
        long next = list.size() >= n ? list.getLast().seq() : Math.max(from, Math.min(to, cap.currentSeq()));
        boolean evicted = cap.oldestSeq() > from + 1 && from < Math.min(to, cap.currentSeq());
        return new MessagePage(view(s), list, next, evicted);
    }

    /** 按 Call-ID 汇总会话捕获到的消息（对话视图）。 */
    public List<CallSummary> calls(long id) {
        load(id);
        Live s = sessions.get(id);
        SipTraceCapture cap = s == null ? null : captures.get(s.nodeId);
        if (cap == null) {
            return List.of();
        }
        Map<String, List<SipMessage>> byCall = new LinkedHashMap<>();
        for (SipMessage m : cap.messages(s.firstSeq, filter(s, s.lastSeq, null, null), Integer.MAX_VALUE)) {
            if (m.callId() != null && (byCall.containsKey(m.callId()) || byCall.size() < MAX_CALLS)) {
                byCall.computeIfAbsent(m.callId(), k -> new ArrayList<>()).add(m);
            }
        }
        List<CallSummary> result = new ArrayList<>();
        byCall.forEach((cid, msgs) -> {
            SipMessage first = msgs.getFirst();
            SipMessage last = msgs.getLast();
            Integer lastStatus = null;
            for (SipMessage m : msgs) {
                if (m.statusCode() != null) {
                    lastStatus = m.statusCode();
                }
            }
            result.add(new CallSummary(cid, first.method(), msgs.size(), first.receivedAt(), last.receivedAt(), lastStatus,
                    first.from(), first.to(), msgs.stream().anyMatch(SipMessage::incomplete)));
        });
        result.sort(Comparator.comparing(CallSummary::lastAt).reversed());
        return result;
    }

    private static Predicate<SipMessage> filter(Live s, long toSeq, String callId, String keyword) {
        String cid = StringUtils.hasText(callId) ? callId.trim() : null;
        String kw = StringUtils.hasText(keyword) ? keyword.trim().toLowerCase(Locale.ROOT) : null;
        return m -> m.seq() <= toSeq
                && (m.profile() == null || m.profile().equals(s.profile))
                && (cid == null || cid.equals(m.callId()))
                && (kw == null || m.text().toLowerCase(Locale.ROOT).contains(kw));
    }

    /** 节点的 SIP Trace 状态：核心日志级别、各 Profile 的托管 / 捕获情况、上限。 */
    public NodeStatus status(NodeInfo node) {
        boolean online = connections.isOnline(node.id());
        LogHub.CoreLevel core = online ? logHub.coreLevel(node.id()) : null;
        Set<String> names = new TreeSet<>(runtimeCache.knownProfiles(node.id()));
        Set<String> runningNames = new HashSet<>();
        runtimeCache.profiles(node.id()).forEach(p -> {
            names.add(p.name());
            runningNames.add(p.name());
        });
        Map<String, int[]> counts = new HashMap<>();
        for (Live s : sessions.values()) {
            if (s.active && s.nodeId == node.id()) {
                names.add(s.profile);
                counts.computeIfAbsent(s.profile, k -> new int[2])[s.mode == Mode.MANAGED ? 0 : 1]++;
            }
        }
        Set<String> offPending = new HashSet<>();
        mapper.selectList(Wrappers.<SipTraceSessionEntity>lambdaQuery()
                        .eq(SipTraceSessionEntity::getNodeId, node.id())
                        .in(SipTraceSessionEntity::getOffStatus, OffStatus.PENDING.name(), OffStatus.FAILED.name()))
                .forEach(e -> {
                    offPending.add(e.getProfile());
                    names.add(e.getProfile());
                });
        List<ProfileStatus> profiles = new ArrayList<>();
        for (String name : names) {
            int[] c = counts.getOrDefault(name, new int[2]);
            profiles.add(new ProfileStatus(name, runningNames.contains(name), c[0], c[1], c[0] > 0, offPending.contains(name)));
        }
        List<String> notes = new ArrayList<>();
        Boolean coreOk = core == null ? null : core.level() >= DEBUG_LEVEL;
        if (Boolean.FALSE.equals(coreOk)) {
            notes.add("核心日志级别为 " + core.name() + "，低于 DEBUG，siptrace 输出不会送达平台；平台不修改日志级别，如需调整请评估负载后自行设置");
        } else if (online && core == null) {
            notes.add("无法查询核心日志级别；若低于 DEBUG，将捕获不到 SIP 消息");
        }
        notes.add("FreeSWITCH 没有只读命令可查询 siptrace 状态：平台只关闭自己开启的跟踪；如该 Profile 的 siptrace 已在平台外开启，请选择“仅捕获”，否则结束时平台会将其关闭");
        notes.add("跟踪输出不含 Profile，同一节点多个 Profile 同时跟踪时消息混合，所属 Profile 按本端地址与 Call-ID 推断");
        SipTraceCapture cap = captures.get(node.id());
        int onNode = (int) sessions.values().stream().filter(x -> x.active && x.nodeId == node.id()).count();
        return new NodeStatus(node.id(), node.name(), online, core == null ? null : core.name(),
                core == null ? null : core.level(), coreOk, cap != null && cap.isOpen(), cap != null && cap.connected(),
                cap == null ? 0 : cap.size(), activeNodeIds().size(), settings.intValue(Setting.SIP_TRACE_MAX_NODES), onNode,
                settings.intValue(Setting.SIP_TRACE_MAX_SESSIONS_PER_NODE), profiles, notes);
    }

    private SessionView view(Live s) {
        SipTraceCapture cap = captures.get(s.nodeId);
        SipTraceSessionEntity e = s.e;
        long captured = s.captured.get();
        long dropped = s.dropped.get();
        return new SessionView(s.id, s.nodeId, e.getNodeName(), s.profile, e.getMode(), e.getStatus(), s.active, true,
                Boolean.TRUE.equals(e.getTurnedOn()), e.getOffStatus(), nz(e.getOffAttempts()), e.getOffError(), e.getOffAt(),
                e.getUserId(), e.getUsername(), e.getStartedAt(), e.getLeaseUntil(), e.getMaxUntil(), e.getEndedAt(),
                e.getEndReason(), e.getStoppedBy(), captured, dropped, s.incomplete || dropped > 0,
                s.active && cap != null && cap.connected(), List.copyOf(s.notes));
    }

    private SessionView view(SipTraceSessionEntity row) {
        Live s = sessions.get(row.getId());
        if (s != null) {
            return view(s);
        }
        return new SessionView(row.getId(), row.getNodeId(), row.getNodeName(), row.getProfile(), row.getMode(),
                row.getStatus(), Status.ACTIVE.name().equals(row.getStatus()), false, Boolean.TRUE.equals(row.getTurnedOn()),
                row.getOffStatus(), nz(row.getOffAttempts()), row.getOffError(), row.getOffAt(), row.getUserId(),
                row.getUsername(), row.getStartedAt(), row.getLeaseUntil(), row.getMaxUntil(), row.getEndedAt(),
                row.getEndReason(), row.getStoppedBy(), nz(row.getCapturedCount()), nz(row.getDroppedCount()),
                nz(row.getDroppedCount()) > 0, false, List.of());
    }

    private static String offDescription(SipTraceSessionEntity e) {
        String off = e.getOffStatus();
        if (off == null) {
            return "进行中";
        }
        return switch (OffStatus.valueOf(off)) {
            case NOT_OWNER -> Mode.CAPTURE_ONLY.name().equals(e.getMode()) ? "仅捕获，未下发开关" : "仍有其他托管会话，未关闭 siptrace";
            case PENDING -> "siptrace 待关闭" + (e.getOffError() == null ? "" : "：" + e.getOffError());
            case DONE -> "已关闭 siptrace";
            case FAILED -> "关闭 siptrace 失败：" + e.getOffError();
            case ABANDONED -> "无法关闭：" + e.getOffError();
        };
    }

    // ------------------------------------------------------------------ capture callbacks（日志线程，无锁）

    @Override
    public void onMessage(long nodeId, SipMessage m) {
        for (Live s : sessions.values()) {
            if (s.active && s.nodeId == nodeId && (m.profile() == null || m.profile().equals(s.profile))) {
                s.captured.incrementAndGet();
            }
        }
    }

    @Override
    public void onLoss(long nodeId, String reason, int dropped) {
        for (Live s : sessions.values()) {
            if (s.active && s.nodeId == nodeId) {
                s.dropped.addAndGet(dropped);
                s.incomplete = true;
                s.note(reason);
            }
        }
    }

    // ------------------------------------------------------------------ lifecycle

    /** 每 5 秒在后台线程检查租约、补发关闭、释放连接与过期会话。 */
    @Scheduled(fixedDelay = 5000)
    public void tick() {
        if (!shuttingDown && sweepQueued.compareAndSet(false, true)) {
            submit(() -> {
                try {
                    sweep();
                } finally {
                    sweepQueued.set(false);
                }
            });
        }
    }

    void sweep() {
        Instant now = Instant.now(clock);
        for (Live s : List.copyOf(sessions.values())) {
            if (!s.active) {
                continue;
            }
            if (!now.isBefore(s.maxUntil)) {
                end(s, "已达到单个会话最长时长，自动停止", null, true);
            } else if (now.isAfter(s.leaseUntil)) {
                end(s, "租约到期（页面已关闭或未续期），自动停止", null, true);
            }
        }
        if (Duration.between(lastOffScan, now).toSeconds() >= 15) {
            lastOffScan = now;
            retryPendingOffs(null, false);
        }
        Duration retain = Duration.ofMinutes(settings.intValue(Setting.SIP_TRACE_RETAIN_MINUTES));
        sessions.values().removeIf(s -> !s.active && s.endedAt != null && s.endedAt.plus(retain).isBefore(now));
        captures.forEach((nodeId, cap) -> {
            cap.flushStale(now);
            boolean anyActive = sessions.values().stream().anyMatch(s -> s.active && s.nodeId == nodeId);
            if (anyActive) {
                refreshContext(nodeId);
                return;
            }
            cap.scheduleRelease(now.plus(RELEASE_GRACE));
            if (cap.releaseDue(now)) {
                cap.close();
            }
            boolean referenced = sessions.values().stream().anyMatch(s -> s.nodeId == nodeId);
            if (!referenced && !cap.isOpen()) {
                captures.remove(nodeId, cap);
            }
        });
    }

    /**
     * 补发待关闭的跟踪。
     *
     * @param nodeId        只处理该节点（null 为全部）
     * @param includeFailed 是否也重试已判定失败的（节点重新连接时再尝试一次）
     */
    private void retryPendingOffs(Long nodeId, boolean includeFailed) {
        List<String> statuses = includeFailed ? List.of(OffStatus.PENDING.name(), OffStatus.FAILED.name())
                : List.of(OffStatus.PENDING.name());
        List<SipTraceSessionEntity> rows;
        try {
            rows = mapper.selectList(Wrappers.<SipTraceSessionEntity>lambdaQuery()
                    .eq(nodeId != null, SipTraceSessionEntity::getNodeId, nodeId)
                    .in(SipTraceSessionEntity::getOffStatus, statuses));
        } catch (RuntimeException ex) {
            log.warn("加载待关闭的 SIP Trace 会话失败: {}", ex.getMessage());
            return;
        }
        LocalDateTime now = LocalDateTime.now(clock);
        for (SipTraceSessionEntity row : rows) {
            SipTraceSessionEntity e = entityOf(row);
            int attempts = nz(e.getOffAttempts());
            // 失败退避：第 n 次失败后等待 30·2^n 秒（最长 10 分钟）；节点重连时立即尝试
            long backoffSec = Math.min(600, 30L << Math.min(attempts, 5));
            if (nodeId == null && attempts > 0 && e.getUpdatedAt() != null && e.getUpdatedAt().plusSeconds(backoffSec).isAfter(now)) {
                continue;
            }
            synchronized (groupLock(e.getNodeId(), e.getProfile())) {
                if (includeFailed && OffStatus.FAILED.name().equals(e.getOffStatus())) {
                    e.setOffStatus(OffStatus.PENDING.name());
                    e.setOffAttempts(MAX_OFF_ATTEMPTS - 1);
                }
                attemptOff(e);
            }
        }
    }

    /** 节点重新连接：对进行中的托管跟踪补发 on（FreeSWITCH 可能已重启），并补发待关闭的 off。 */
    @EventListener
    public void onNodeState(NodeStateChangedEvent event) {
        if (event.to() == null || !event.to().isOnline() || event.from() != null && event.from().isOnline()) {
            return;
        }
        long nodeId = event.nodeId();
        submit(() -> {
            resendOn(nodeId);
            retryPendingOffs(nodeId, true);
        });
    }

    private void resendOn(long nodeId) {
        Map<String, List<Live>> groups = new LinkedHashMap<>();
        for (Live s : sessions.values()) {
            if (s.active && s.nodeId == nodeId && s.mode == Mode.MANAGED && Boolean.TRUE.equals(s.e.getTurnedOn())) {
                groups.computeIfAbsent(s.profile, k -> new ArrayList<>()).add(s);
            }
        }
        // 加入已开启跟踪的会话（turnedOn=false）也需要补发：以分组中仍进行的任一托管会话为准
        for (Live s : sessions.values()) {
            if (s.active && s.nodeId == nodeId && s.mode == Mode.MANAGED && !groups.containsKey(s.profile)) {
                groups.computeIfAbsent(s.profile, k -> new ArrayList<>()).add(s);
            }
        }
        groups.forEach((profile, list) -> {
            synchronized (groupLock(nodeId, profile)) {
                List<Live> still = list.stream().filter(x -> x.active).toList();
                if (still.isEmpty()) {
                    return;
                }
                String cmd = command(profile, true);
                long start = System.nanoTime();
                boolean ok;
                String result;
                try {
                    CommandResult r = exec(nodeId, cmd, controlTimeout());
                    ok = !SipControlService.failed(r);
                    result = MaskUtils.maskAuth(r.text());
                } catch (RuntimeException ex) {
                    ok = false;
                    result = ex.getMessage();
                }
                for (Live s : still) {
                    s.incomplete = true;
                    s.note(ok ? "节点连接曾中断，恢复后已重新下发 siptrace on；中断期间的消息缺失"
                            : "节点连接恢复后重新下发 siptrace on 失败: " + result);
                }
                Live owner = still.getFirst();
                auditService.recordFor(owner.e.getUserId(), owner.e.getUsername(), "SIP_TRACE_ON_RESEND", nodeId,
                        profile + " #" + owner.id, cmd, ok, MaskUtils.truncate(result, 200),
                        (System.nanoTime() - start) / 1_000_000);
            }
        });
    }

    @EventListener
    public void onNodeChanged(NodeChangedEvent event) {
        boolean deleted = event.kind() == NodeChangedEvent.Kind.DELETED;
        if (!deleted && !event.connectionChanged()) {
            return;
        }
        long nodeId = event.nodeId();
        submit(() -> {
            String reason = deleted ? "节点已删除" : "节点连接参数已变更或节点已禁用";
            for (Live s : List.copyOf(sessions.values())) {
                if (s.nodeId == nodeId && s.active) {
                    end(s, reason, null, true);
                }
            }
            SipTraceCapture cap = captures.remove(nodeId);
            if (cap != null) {
                cap.close();
            }
            if (deleted) {
                sessions.values().removeIf(s -> s.nodeId == nodeId);
                retryPendingOffs(nodeId, true);
                groupLocks.keySet().removeIf(k -> k.startsWith(nodeId + "|"));
            }
        });
    }

    /**
     * 平台重启后接管遗留会话：进行中的会话已无法继续捕获，全部结束；托管会话所在 Profile 的跟踪
     * 标记为待关闭（不确定节点当前状态，按“平台开启、仍未关闭”处理），节点在线后补发 off。不重新开启跟踪。
     */
    @EventListener(ApplicationReadyEvent.class)
    @Order(5)
    public void recover() {
        List<SipTraceSessionEntity> active;
        try {
            active = mapper.selectList(Wrappers.<SipTraceSessionEntity>lambdaQuery()
                    .eq(SipTraceSessionEntity::getStatus, Status.ACTIVE.name()).orderByAsc(SipTraceSessionEntity::getId));
        } catch (RuntimeException e) {
            log.warn("加载遗留的 SIP Trace 会话失败: {}", e.getMessage());
            return;
        }
        Map<String, SipTraceSessionEntity> lastManaged = new HashMap<>();
        for (SipTraceSessionEntity e : active) {
            if (sessions.containsKey(e.getId())) {
                continue;
            }
            e.setStatus(Status.ENDED.name());
            e.setEndedAt(LocalDateTime.now(clock));
            e.setEndReason("平台重启，会话已结束");
            e.setOffStatus(OffStatus.NOT_OWNER.name());
            if (Mode.MANAGED.name().equals(e.getMode())) {
                lastManaged.put(e.getNodeId() + "|" + e.getProfile(), e);
            }
        }
        for (SipTraceSessionEntity e : lastManaged.values()) {
            e.setOffStatus(OffStatus.PENDING.name());
            e.setOffError("平台重启前跟踪未关闭，节点在线后补发关闭");
        }
        for (SipTraceSessionEntity e : active) {
            if (!sessions.containsKey(e.getId())) {
                persist(e);
            }
        }
        if (!active.isEmpty()) {
            log.info("结束 {} 个遗留的 SIP Trace 会话，{} 个 Profile 待补发关闭", active.size(), lastManaged.size());
        }
    }

    /** 平台正常停止：在有限时间内关闭平台开启的跟踪，未完成的在下次启动后补发。 */
    @PreDestroy
    public void shutdown() {
        shuttingDown = true;
        worker.shutdownNow();
        Instant deadline = Instant.now(clock).plus(SHUTDOWN_BUDGET);
        for (Live s : List.copyOf(sessions.values())) {
            if (s.active) {
                end(s, "平台停止", null, Instant.now(clock).isBefore(deadline));
            }
        }
        captures.values().forEach(SipTraceCapture::close);
        captures.clear();
    }

    // ------------------------------------------------------------------ helpers

    private void submit(Runnable task) {
        if (shuttingDown) {
            return;
        }
        try {
            worker.execute(() -> {
                try {
                    task.run();
                } catch (RuntimeException e) {
                    log.warn("SIP Trace 后台任务异常: {}", e.getMessage(), e);
                }
            });
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // 正在停止
        }
    }

    private void afterSessionsChanged(long nodeId) {
        refreshContext(nodeId);
        SipTraceCapture cap = captures.get(nodeId);
        if (cap != null && sessions.values().stream().noneMatch(s -> s.active && s.nodeId == nodeId)) {
            cap.scheduleRelease(Instant.now(clock).plus(RELEASE_GRACE));
        }
    }

    /** 更新捕获的 Profile 推断依据：本端地址与当前有会话的 Profile。 */
    private void refreshContext(long nodeId) {
        SipTraceCapture cap = captures.get(nodeId);
        if (cap == null) {
            return;
        }
        Map<String, String> endpoints = new HashMap<>();
        for (ProfileSummary p : runtimeCache.profiles(nodeId)) {
            Set<String> eps = new HashSet<>();
            if (p.url() != null) {
                SipMessage.collectEndpoints(p.url(), eps, "udp");
            }
            if (p.sipIp() != null && p.sipPort() != null) {
                eps.add(p.sipIp().toLowerCase(Locale.ROOT) + ":" + p.sipPort());
            }
            eps.forEach(ep -> endpoints.putIfAbsent(ep, p.name()));
        }
        Set<String> traced = new HashSet<>();
        sessions.values().forEach(s -> {
            if (s.active && s.nodeId == nodeId) {
                traced.add(s.profile);
            }
        });
        cap.context(endpoints, traced);
    }

    private List<Live> activeIn(long nodeId, String profile) {
        List<Live> list = new ArrayList<>();
        for (Live s : sessions.values()) {
            if (s.active && s.nodeId == nodeId && s.profile.equals(profile)) {
                list.add(s);
            }
        }
        return list;
    }

    private Set<Long> activeNodeIds() {
        Set<Long> ids = new HashSet<>();
        sessions.values().forEach(s -> {
            if (s.active) {
                ids.add(s.nodeId);
            }
        });
        return ids;
    }

    private Object groupLock(long nodeId, String profile) {
        return groupLocks.computeIfAbsent(nodeId + "|" + profile, k -> new Object());
    }

    private long seqOf(long nodeId) {
        SipTraceCapture cap = captures.get(nodeId);
        return cap == null ? Long.MAX_VALUE : cap.currentSeq();
    }

    private Live requireActive(long id) {
        Live s = sessions.get(id);
        if (s == null || !s.active) {
            load(id);
            throw BizException.conflict("会话已结束");
        }
        return s;
    }

    private SipTraceSessionEntity load(long id) {
        Live s = sessions.get(id);
        if (s != null) {
            return s.e;
        }
        SipTraceSessionEntity e = mapper.selectById(id);
        if (e == null) {
            throw BizException.notFound("SIP Trace 会话不存在");
        }
        return e;
    }

    /** 内存中有该会话时使用内存中的实体，保证同一会话只有一份可变状态。 */
    private SipTraceSessionEntity entityOf(SipTraceSessionEntity row) {
        Live s = sessions.get(row.getId());
        return s != null ? s.e : row;
    }

    private void persist(SipTraceSessionEntity e) {
        e.setUpdatedAt(LocalDateTime.now(clock));
        try {
            mapper.updateById(e);
        } catch (RuntimeException ex) {
            log.warn("保存 SIP Trace 会话 {} 失败: {}", e.getId(), ex.getMessage());
        }
    }

    private CommandResult exec(long nodeId, String cmd, Duration timeout) {
        return gateway.executeSync(CommandRequest.api(nodeId, cmd).timeout(timeout).build());
    }

    private Duration controlTimeout() {
        return Duration.ofSeconds(Math.min(30, settings.intValue(Setting.CONTROL_OP_TIMEOUT_SEC)));
    }

    static String command(String profile, boolean on) {
        return "sofia profile " + profile + " siptrace " + (on ? "on" : "off");
    }

    private static LocalDateTime min(LocalDateTime a, LocalDateTime b) {
        return a.isBefore(b) ? a : b;
    }

    private Instant instant(LocalDateTime t) {
        return t == null ? Instant.MAX : t.atZone(clock.getZone()).toInstant();
    }

    private static int clamp(int v, int lo, int hi) {
        return Math.max(lo, Math.min(hi, v));
    }

    private static int nz(Integer v) {
        return v == null ? 0 : v;
    }

    /** 测试用：立即执行一次后台检查（同步）。 */
    void sweepNowForTest() throws Exception {
        java.util.concurrent.CompletableFuture.runAsync(this::sweep, worker).get(30, TimeUnit.SECONDS);
    }
}
