package io.github.xxd763795151.fsconsole.siptest;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.xxd763795151.esl.event.EslEvent;
import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.esl.BackgroundJobListener;
import io.github.xxd763795151.fsconsole.esl.ChannelEventConnection;
import io.github.xxd763795151.fsconsole.esl.CommandRequest;
import io.github.xxd763795151.fsconsole.esl.CommandResult;
import io.github.xxd763795151.fsconsole.esl.EslCommandGateway;
import io.github.xxd763795151.fsconsole.esl.NodeConnectionManager;
import io.github.xxd763795151.fsconsole.esl.NodeStateChangedEvent;
import io.github.xxd763795151.fsconsole.node.dto.NodeChangedEvent;
import io.github.xxd763795151.fsconsole.system.audit.AuditService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.BeanUtils;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/**
 * 进行中终端测试的状态跟踪。
 * <p>
 * 每个节点按需建立一条 Channel 事件连接，只按 Unique-ID 接收本平台测试创建的 Channel 的事件，
 * 不扫描、不订阅节点上的其他通话。状态以事件和 originate 的后台结果为准；
 * 连接中断、事件丢失或平台重启后标记“状态待确认”，恢复后按 UUID 核验实际通话，不会重新发起呼叫。
 * <p>
 * 事件在 ESL worker 线程处理，写库与审计交给单独的写入线程，不阻塞事件分发。
 */
@Component
public class SipTestTracker implements BackgroundJobListener {

    private static final Logger log = LoggerFactory.getLogger(SipTestTracker.class);
    /** 超过各阶段上限后额外等待的时间，之后平台主动挂断。 */
    private static final Duration GRACE = Duration.ofSeconds(15);
    private static final Duration CHANNEL_READY_TIMEOUT = Duration.ofSeconds(5);
    private static final Duration CHANNEL_IDLE_CLOSE = Duration.ofSeconds(60);
    /** originate 返回失败后等待挂断事件的时间，超时按 UUID 核验。 */
    private static final Duration JOB_ERROR_SETTLE = Duration.ofSeconds(5);

    private final NodeConnectionManager connections;
    private final EslCommandGateway gateway;
    private final SipTestTaskMapper mapper;
    private final AuditService auditService;

    private final Map<Long, Active> active = new ConcurrentHashMap<>();
    private final Map<String, Active> byUuid = new ConcurrentHashMap<>();
    private final Map<String, Active> byJob = new ConcurrentHashMap<>();
    private final Map<Long, NodeChannel> channels = new ConcurrentHashMap<>();
    /** originate 结果可能先于提交回执被处理，暂存尚未登记的 Job 结果。 */
    private final Cache<String, EslEvent> earlyResults = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofMinutes(1))
            .maximumSize(1000)
            .build();
    private final ExecutorService writer = Executors.newSingleThreadExecutor(
            Thread.ofPlatform().name("sip-test-writer").daemon(true).factory());

    public SipTestTracker(NodeConnectionManager connections, EslCommandGateway gateway, SipTestTaskMapper mapper,
                          AuditService auditService) {
        this.connections = connections;
        this.gateway = gateway;
        this.mapper = mapper;
        this.auditService = auditService;
    }

    // ------------------------------------------------------------------ queries

    public int activeCount() {
        return active.size();
    }

    public int activeCount(long nodeId) {
        return (int) active.values().stream().filter(a -> a.nodeId == nodeId).count();
    }

    /** 该终端（节点 + Profile + Call-ID）是否已有进行中的测试。 */
    public boolean hasActiveFor(long nodeId, String profile, String callId) {
        for (Active a : active.values()) {
            synchronized (a) {
                SipTestTaskEntity t = a.task;
                if (a.nodeId == nodeId && (profile.equals(t.getAProfile()) && callId.equals(t.getACallId())
                        || profile.equals(t.getBProfile()) && callId.equals(t.getBCallId()))) {
                    return true;
                }
            }
        }
        return false;
    }

    /** 进行中任务的最新状态副本；已结束的任务返回 empty（以数据库为准）。 */
    public Optional<SipTestTaskEntity> snapshot(long taskId) {
        Active a = active.get(taskId);
        if (a == null) {
            return Optional.empty();
        }
        synchronized (a) {
            return Optional.of(copy(a.task));
        }
    }

    public boolean isActive(long taskId) {
        return active.containsKey(taskId);
    }

    // ------------------------------------------------------------------ lifecycle of a task

    /** 登记新任务（已入库、尚未下发 originate）。由调用方在并发检查的同一临界区内调用。 */
    public void register(SipTestTaskEntity task) {
        Active a = new Active(task);
        active.put(task.getId(), a);
        byUuid.put(task.getUuidA(), a);
        if (task.getUuidB() != null) {
            byUuid.put(task.getUuidB(), a);
        }
    }

    /**
     * 确保节点的 Channel 事件连接就绪，并为任务的各条 Channel 添加过滤条件。必须在下发 originate 之前完成，
     * 否则可能漏掉早期事件。
     */
    public void prepareEvents(long taskId) {
        Active a = active.get(taskId);
        if (a == null) {
            throw BizException.notFound("任务不存在");
        }
        NodeChannel ch = channel(a.nodeId);
        try {
            ch.conn.connected().get(CHANNEL_READY_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            if (!ch.conn.isReady()) {
                throw new IllegalStateException("not ready");
            }
            for (String uuid : a.uuids()) {
                ch.conn.addFilter(uuid).get(CHANNEL_READY_TIMEOUT.toMillis(), TimeUnit.MILLISECONDS);
            }
        } catch (Exception e) {
            if (e instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new BizException(HttpStatus.SERVICE_UNAVAILABLE, "节点测试事件通道未就绪，无法跟踪测试进度，请稍后重试");
        }
    }

    /** originate 已提交（收到 +OK Job-UUID）。 */
    public void submitted(long taskId, String jobUuid) {
        Active a = active.get(taskId);
        if (a == null || jobUuid == null) {
            return;
        }
        synchronized (a) {
            a.task.setJobUuid(jobUuid);
            persist(a);
        }
        byJob.put(jobUuid, a);
        EslEvent early = earlyResults.getIfPresent(jobUuid);
        if (early != null) {
            earlyResults.invalidate(jobUuid);
            onBackgroundJob(a.nodeId, early);
        }
    }

    /** 下发前或下发时失败：命令未执行，直接结束任务。 */
    public void submitFailed(long taskId, String reason) {
        Active a = active.get(taskId);
        if (a == null) {
            return;
        }
        synchronized (a) {
            finish(a, SipTestResult.FAILED, "命令未能下发：" + reason);
        }
    }

    /**
     * 请求结束测试：挂断本任务创建的所有 Channel（仅限这些 UUID）。最终结果仍以挂断事件为准。
     *
     * @return 已发送挂断的 UUID
     */
    public List<String> requestStop(long taskId) {
        Active a = active.get(taskId);
        if (a == null) {
            throw BizException.conflict("测试已结束");
        }
        List<String> uuids;
        synchronized (a) {
            if (a.ended) {
                throw BizException.conflict("测试已结束");
            }
            a.task.setCancelRequested(true);
            persist(a);
            uuids = a.liveUuids();
        }
        uuids.forEach(u -> kill(a, u));
        return uuids;
    }

    // ------------------------------------------------------------------ events

    private void onChannelEvent(long nodeId, EslEvent e) {
        String uuid = e.uniqueId();
        Active a = uuid == null ? null : byUuid.get(uuid);
        if (a == null || a.nodeId != nodeId) {
            return;
        }
        boolean legA = uuid.equals(a.task.getUuidA());
        boolean killAfter = false;
        synchronized (a) {
            if (a.ended) {
                return;
            }
            SipTestTaskEntity t = a.task;
            LocalDateTime now = LocalDateTime.now();
            if (legA) {
                a.aSeen = true;
            } else {
                a.bSeen = true;
            }
            switch (e.name()) {
                case "CHANNEL_PROGRESS", "CHANNEL_PROGRESS_MEDIA" -> {
                    if (legA && phase(t) == SipTestPhase.SUBMITTED) {
                        setPhase(t, SipTestPhase.RINGING_A);
                        t.setADetail("振铃中");
                    } else if (!legA && phase(t).ordinal() < SipTestPhase.RINGING_B.ordinal()) {
                        setPhase(t, SipTestPhase.RINGING_B);
                        t.setBDetail("振铃中");
                    }
                }
                case "CHANNEL_ANSWER" -> {
                    if (legA) {
                        t.setAAnsweredAt(now);
                        t.setADetail("已接听");
                        advance(t, a.type == SipTestType.BRIDGE ? SipTestPhase.CALLING_B : SipTestPhase.ANSWERED_A);
                        if (a.type == SipTestType.BRIDGE) {
                            t.setBDetail("呼叫中");
                        }
                    } else {
                        t.setBAnsweredAt(now);
                        t.setBDetail("已接听");
                        advance(t, SipTestPhase.ANSWERED_B);
                    }
                }
                case "CHANNEL_BRIDGE" -> {
                    if (t.getBridgedAt() == null) {
                        t.setBridgedAt(now);
                        advance(t, SipTestPhase.BRIDGED);
                    }
                }
                case "PLAYBACK_START" -> {
                    if (legA && a.type == SipTestType.PLAYBACK && phase(t) != SipTestPhase.PLAYED) {
                        setPhase(t, SipTestPhase.PLAYING);
                        t.setADetail("播放中");
                    }
                }
                case "PLAYBACK_STOP" -> {
                    if (legA && a.type == SipTestType.PLAYBACK && "done".equalsIgnoreCase(e.header("Playback-Status"))) {
                        t.setPlayedCount((t.getPlayedCount() == null ? 0 : t.getPlayedCount()) + 1);
                    }
                }
                case "CHANNEL_EXECUTE_COMPLETE" -> onExecuteComplete(a, legA, e);
                case "CHANNEL_HANGUP_COMPLETE" -> onHangup(a, legA, e);
                default -> {
                    return;
                }
            }
            if (!a.ended) {
                // 结束请求发出时 Channel 可能尚未创建：Channel 出现后补发挂断
                killAfter = Boolean.TRUE.equals(t.getCancelRequested()) && !"CHANNEL_HANGUP_COMPLETE".equals(e.name())
                        && !a.killed.contains(uuid);
                persist(a);
            }
        }
        if (killAfter) {
            kill(a, uuid);
        }
    }

    private void onExecuteComplete(Active a, boolean legA, EslEvent e) {
        if (!legA) {
            return;
        }
        String app = e.application();
        String response = e.applicationResponse();
        if (response == null) {
            response = e.variable("current_application_response");
        }
        if (a.type == SipTestType.PLAYBACK && ("playback".equals(app) || "loop_playback".equals(app))) {
            if ("FILE PLAYED".equals(response)) {
                a.playbackDone = true;
            } else if ("FILE NOT FOUND".equals(response)) {
                a.playbackError = "音频文件不存在或 FreeSWITCH 无读取权限";
            } else if (response != null) {
                a.playbackError = "播放失败（格式不支持、远程地址无法下载或解码失败）：" + response;
            }
        } else if (a.type == SipTestType.BRIDGE && "bridge".equals(app) && a.task.getBridgedAt() == null) {
            String disposition = e.variable("originate_disposition");
            if (disposition == null) {
                disposition = e.variable("DIALSTATUS");
            }
            if (disposition != null && !"SUCCESS".equals(disposition)) {
                a.bridgeFailure = disposition;
            }
        }
    }

    private void onHangup(Active a, boolean legA, EslEvent e) {
        SipTestTaskEntity t = a.task;
        String cause = e.header("Hangup-Cause");
        String disposition = e.variable("sip_hangup_disposition");
        // A、B 两条腿的事件可能在不同分发通道上处理，先挂断方以事件时间戳为准
        Instant at = e.timestamp() != null ? e.timestamp() : Instant.now();
        if (legA) {
            a.aHangupAt = at;
            a.aEnded = true;
            a.aDisposition = disposition;
            t.setAHangupCause(cause);
            t.setADetail(legDetail(t.getAAnsweredAt() != null, cause, disposition));
        } else {
            a.bHangupAt = at;
            a.bEnded = true;
            a.bDisposition = disposition;
            t.setBHangupCause(cause);
            t.setBDetail(legDetail(t.getBAnsweredAt() != null, cause, disposition));
        }
        if (a.aEnded && (a.type == SipTestType.PLAYBACK || !a.bSeen || a.bEnded)) {
            conclude(a);
        }
    }

    private static String legDetail(boolean answered, String cause, String disposition) {
        String who = "recv_bye".equals(disposition) || "recv_cancel".equals(disposition) ? "（终端挂断）"
                : "send_bye".equals(disposition) || "send_cancel".equals(disposition) ? "（FreeSWITCH 挂断）" : "";
        return (answered ? "已挂断：" : "未接通：") + HangupCauses.describe(cause) + who;
    }

    /** 所有 Channel 均已挂断，判定最终结果。 */
    private void conclude(Active a) {
        SipTestTaskEntity t = a.task;
        boolean cancelled = Boolean.TRUE.equals(t.getCancelRequested());
        boolean timeout = a.timeoutKill || "ALLOTTED_TIMEOUT".equals(t.getAHangupCause());
        String aCause = HangupCauses.describe(t.getAHangupCause());
        if (t.getAAnsweredAt() == null) {
            if (cancelled) {
                finish(a, SipTestResult.CANCELLED, "已手动结束测试（A 端尚未接听）");
            } else {
                String why = a.jobError != null ? HangupCauses.describe(a.jobError) : aCause;
                finish(a, SipTestResult.FAILED, (a.type == SipTestType.BRIDGE ? "A 端未接通，未呼叫 B 端：" : "终端未接通，未进入播放：") + why);
            }
            return;
        }
        if (a.type == SipTestType.PLAYBACK) {
            Integer played = t.getPlayedCount();
            boolean done = played != null && played >= t.getLoops()
                    || a.playbackDone && played == null && !"recv_bye".equals(a.aDisposition);
            String playedText = played == null ? "" : "（已播放 " + played + " 次）";
            if (cancelled) {
                finish(a, SipTestResult.CANCELLED, "已手动结束测试" + playedText);
            } else if (done) {
                setPhase(t, SipTestPhase.PLAYED);
                finish(a, SipTestResult.COMPLETED, "播放完成" + playedText + "。表示 FreeSWITCH 已完成媒体播放流程，实际听感需测试人员确认");
            } else if (timeout) {
                finish(a, SipTestResult.TIMEOUT, "达到最大测试时长 " + t.getMaxDurationSec() + " 秒，未完成指定播放次数" + playedText);
            } else if ("recv_bye".equals(a.aDisposition)) {
                finish(a, SipTestResult.INTERRUPTED, "播放中断：终端提前挂断" + playedText);
            } else if (a.playbackError != null) {
                finish(a, SipTestResult.FAILED, a.playbackError);
            } else {
                finish(a, SipTestResult.INTERRUPTED, "播放中断：" + aCause + playedText);
            }
            return;
        }
        // 先挂断方：只有一方是终端主动挂断（recv_bye / recv_cancel 等）时以它为准，否则比较事件时间
        boolean aByPhone = a.aDisposition != null && a.aDisposition.startsWith("recv_");
        boolean bByPhone = a.bDisposition != null && a.bDisposition.startsWith("recv_");
        boolean aFirst = aByPhone != bByPhone ? aByPhone
                : a.bHangupAt == null || a.aHangupAt != null && !a.aHangupAt.isAfter(a.bHangupAt);
        if (t.getBridgedAt() != null) {
            String by = aFirst ? "A 端先挂断" : "B 端先挂断";
            if (cancelled) {
                finish(a, SipTestResult.CANCELLED, "桥接已建立，已手动结束测试");
            } else if (timeout) {
                finish(a, SipTestResult.TIMEOUT, "桥接已建立，达到最大通话时长 " + t.getMaxDurationSec() + " 秒后结束");
            } else {
                finish(a, SipTestResult.COMPLETED, "桥接成功，通话已结束（" + by + "）。桥接成功不代表已验证双向声音正常");
            }
            return;
        }
        String bCause = t.getBHangupCause();
        if (cancelled) {
            finish(a, SipTestResult.CANCELLED, "已手动结束测试（尚未桥接）");
        } else if (timeout) {
            finish(a, SipTestResult.TIMEOUT, "达到最大测试时长，尚未建立桥接");
        } else if (bCause != null && !"ORIGINATOR_CANCEL".equals(bCause)) {
            finish(a, SipTestResult.FAILED, "B 端未接通：" + HangupCauses.describe(bCause) + "，已结束 A 端通话");
        } else if ("ORIGINATOR_CANCEL".equals(bCause) || aFirst && a.bSeen && "recv_bye".equals(a.aDisposition)) {
            finish(a, SipTestResult.FAILED, "A 端在 B 端振铃期间挂断，已取消 B 端呼叫");
        } else if (a.bridgeFailure != null) {
            finish(a, SipTestResult.FAILED, "B 端未接通：" + HangupCauses.describe(a.bridgeFailure) + "，已结束 A 端通话");
        } else {
            finish(a, SipTestResult.FAILED, "未建立桥接：" + aCause);
        }
    }

    @Override
    public void onBackgroundJob(long nodeId, EslEvent event) {
        String jobUuid = event.jobUuid();
        if (jobUuid == null) {
            return;
        }
        Active a = byJob.get(jobUuid);
        if (a == null) {
            earlyResults.put(jobUuid, event);
            // 双重检查：登记与结果到达几乎同时发生时，由后到的一方处理（处理是幂等的）
            a = byJob.get(jobUuid);
            if (a == null) {
                return;
            }
            earlyResults.invalidate(jobUuid);
        }
        if (a.nodeId != nodeId) {
            return;
        }
        String body = event.body() == null ? "" : event.body().trim();
        if (!body.startsWith("-ERR")) {
            return;
        }
        String cause = body.substring(4).trim();
        synchronized (a) {
            if (a.ended || a.jobError != null) {
                return;
            }
            a.jobError = cause.isEmpty() ? "originate 失败" : cause;
            a.jobErrorAt = Instant.now();
            if (!a.aSeen) {
                // Channel 未创建（或事件尚未到达）：没有挂断事件可等，直接结束
                if (Boolean.TRUE.equals(a.task.getCancelRequested())) {
                    finish(a, SipTestResult.CANCELLED, "已手动结束测试（A 端尚未接听）");
                } else {
                    a.task.setADetail("未接通：" + HangupCauses.describe(a.jobError));
                    finish(a, SipTestResult.FAILED, (a.type == SipTestType.BRIDGE ? "A 端未接通，未呼叫 B 端：" : "终端未接通，未进入播放：")
                            + HangupCauses.describe(a.jobError));
                }
            }
        }
    }

    // ------------------------------------------------------------------ watchdog & recovery

    @Scheduled(fixedDelay = 5000)
    public void watchdog() {
        Instant now = Instant.now();
        for (Active a : active.values()) {
            boolean kill = false;
            boolean verify = false;
            synchronized (a) {
                if (a.ended) {
                    continue;
                }
                if (!a.timeoutKill && now.isAfter(a.deadline)) {
                    a.timeoutKill = true;
                    a.timeoutKillAt = now;
                    kill = true;
                } else if (a.timeoutKill && now.isAfter(a.timeoutKillAt.plus(GRACE))) {
                    verify = true;
                }
                if (a.jobErrorAt != null && now.isAfter(a.jobErrorAt.plus(JOB_ERROR_SETTLE))) {
                    verify = true;
                }
                if (Boolean.TRUE.equals(a.task.getUnconfirmed())) {
                    verify = true;
                }
            }
            if (kill) {
                log.info("终端测试 #{} 超过最大时长仍未结束，平台主动挂断", a.task.getId());
                a.liveUuidsSnapshot().forEach(u -> kill(a, u));
            } else if (verify && connections.isOnline(a.nodeId)) {
                verify(a);
            }
        }
        for (Map.Entry<Long, NodeChannel> entry : channels.entrySet()) {
            NodeChannel ch = entry.getValue();
            if (activeCount(entry.getKey()) > 0) {
                ch.idleSince = null;
            } else if (ch.idleSince == null) {
                ch.idleSince = now;
            } else if (now.isAfter(ch.idleSince.plus(CHANNEL_IDLE_CLOSE)) && channels.remove(entry.getKey(), ch)) {
                ch.conn.close();
            }
        }
    }

    /** 按 UUID 核验实际通话：仍存在则恢复跟踪，全部不存在则结束任务。 */
    private void verify(Active a) {
        if (a.verifying) {
            return;
        }
        a.verifying = true;
        Thread.ofVirtual().name("sip-test-verify").start(() -> {
            try {
                List<String> uuids;
                synchronized (a) {
                    uuids = a.uuids();
                }
                boolean anyAlive = false;
                for (String uuid : uuids) {
                    CommandResult r = gateway.executeSync(CommandRequest.api(a.nodeId, "uuid_exists " + uuid).build());
                    anyAlive |= r.ok() && "true".equalsIgnoreCase(r.text());
                }
                if (anyAlive) {
                    prepareEvents(a.task.getId());
                    synchronized (a) {
                        if (!a.ended && Boolean.TRUE.equals(a.task.getUnconfirmed())) {
                            a.task.setUnconfirmed(false);
                            persist(a);
                        }
                    }
                    return;
                }
                synchronized (a) {
                    if (a.ended) {
                        return;
                    }
                    SipTestTaskEntity t = a.task;
                    if (Boolean.TRUE.equals(t.getCancelRequested())) {
                        finish(a, SipTestResult.CANCELLED, "已手动结束测试，通话已不存在");
                    } else if (a.jobError != null && !Boolean.TRUE.equals(t.getUnconfirmed())) {
                        finish(a, SipTestResult.FAILED, "呼叫失败：" + HangupCauses.describe(a.jobError));
                    } else if (a.timeoutKill && !Boolean.TRUE.equals(t.getUnconfirmed())) {
                        finish(a, SipTestResult.TIMEOUT, "超过最大测试时长，平台已结束测试通话");
                    } else {
                        finish(a, SipTestResult.UNKNOWN, "节点连接中断或平台重启期间通话已结束，最终结果无法确认");
                    }
                }
            } catch (RuntimeException e) {
                log.debug("终端测试 #{} 核验失败，稍后重试: {}", a.task.getId(), e.getMessage());
            } finally {
                a.verifying = false;
            }
        });
    }

    /** 平台重启后接管未结束的任务：先标记待确认，节点在线后按 UUID 核验，不重新发起呼叫。 */
    @EventListener(ApplicationReadyEvent.class)
    public void recover() {
        List<SipTestTaskEntity> pending;
        try {
            pending = mapper.selectList(Wrappers.<SipTestTaskEntity>query().isNull("result"));
        } catch (RuntimeException e) {
            log.warn("加载未结束的终端测试失败: {}", e.getMessage());
            return;
        }
        for (SipTestTaskEntity t : pending) {
            t.setUnconfirmed(true);
            register(t);
            Active a = active.get(t.getId());
            synchronized (a) {
                a.aSeen = true;
                persist(a);
            }
        }
        if (!pending.isEmpty()) {
            log.info("接管 {} 个未结束的终端测试，待节点在线后核验", pending.size());
        }
    }

    @EventListener
    public void onNodeState(NodeStateChangedEvent event) {
        if (event.to().isOnline()) {
            return;
        }
        markUnconfirmed(event.nodeId());
    }

    @EventListener
    public void onNodeChanged(NodeChangedEvent event) {
        if (event.kind() != NodeChangedEvent.Kind.DELETED) {
            return;
        }
        NodeChannel ch = channels.remove(event.nodeId());
        if (ch != null) {
            ch.conn.close();
        }
        for (Active a : active.values()) {
            if (a.nodeId == event.nodeId()) {
                synchronized (a) {
                    finish(a, SipTestResult.UNKNOWN, "节点已删除，最终结果无法确认");
                }
            }
        }
    }

    private void markUnconfirmed(long nodeId) {
        for (Active a : active.values()) {
            if (a.nodeId != nodeId) {
                continue;
            }
            synchronized (a) {
                if (!a.ended && !Boolean.TRUE.equals(a.task.getUnconfirmed())) {
                    a.task.setUnconfirmed(true);
                    persist(a);
                }
            }
        }
    }

    // ------------------------------------------------------------------ internals

    private NodeChannel channel(long nodeId) {
        return channels.compute(nodeId, (id, existing) -> {
            if (existing != null) {
                existing.idleSince = null;
                return existing;
            }
            NodeChannel created = new NodeChannel();
            created.conn = connections.openChannelEvents(id, e -> onChannelEvent(id, e), () -> markUnconfirmed(id),
                    ready -> {
                        if (ready) {
                            created.everReady = true;
                        } else if (created.everReady) {
                            // 断开期间的事件丢失，恢复后需要核验
                            markUnconfirmed(id);
                        }
                    });
            return created;
        });
    }

    private void kill(Active a, String uuid) {
        synchronized (a) {
            a.killed.add(uuid);
        }
        gateway.execute(CommandRequest.api(a.nodeId, "uuid_kill " + uuid + " MANAGER_REQUEST").build())
                .whenComplete((r, e) -> {
                    if (e != null) {
                        log.debug("终端测试 #{} 挂断 {} 失败: {}", a.task.getId(), uuid, e.getMessage());
                    }
                });
    }

    /** 调用方持有 a 的锁。 */
    private void finish(Active a, SipTestResult result, String message) {
        if (a.ended) {
            return;
        }
        a.ended = true;
        SipTestTaskEntity t = a.task;
        LocalDateTime now = LocalDateTime.now();
        t.setResult(result.name());
        t.setResultMsg(message);
        t.setUnconfirmed(result == SipTestResult.UNKNOWN);
        t.setEndedAt(now);
        t.setDurationMs(Duration.between(t.getStartedAt().atZone(ZoneId.systemDefault()).toInstant(), Instant.now()).toMillis());
        active.remove(t.getId(), a);
        for (String uuid : a.uuids()) {
            byUuid.remove(uuid, a);
        }
        if (t.getJobUuid() != null) {
            byJob.remove(t.getJobUuid(), a);
        }
        NodeChannel ch = channels.get(a.nodeId);
        if (ch != null) {
            for (String uuid : a.uuids()) {
                ch.conn.removeFilter(uuid).exceptionally(e -> null);
            }
        }
        persist(a);
        SipTestTaskEntity snapshot = copy(t);
        writer.execute(() -> audit(snapshot));
    }

    private void audit(SipTestTaskEntity t) {
        String target = t.getAProfile() + "/" + t.getAUser() + " " + t.getAContact()
                + (t.getBUser() == null ? "" : " ⇄ " + t.getBProfile() + "/" + t.getBUser() + " " + t.getBContact());
        String detail = "任务 #" + t.getId() + " " + t.getTestType() + " A=" + t.getUuidA()
                + (t.getUuidB() == null ? "" : " B=" + t.getUuidB());
        auditService.recordFor(t.getUserId(), t.getUsername(), "SIP_TEST_RESULT", t.getNodeId(), target, detail,
                SipTestResult.COMPLETED.name().equals(t.getResult()), t.getResult() + " " + t.getResultMsg(),
                t.getDurationMs() == null ? 0 : t.getDurationMs());
    }

    /** 调用方持有 a 的锁。写库按提交顺序执行。 */
    private void persist(Active a) {
        a.task.setUpdatedAt(LocalDateTime.now());
        SipTestTaskEntity snapshot = copy(a.task);
        writer.execute(() -> {
            try {
                mapper.updateById(snapshot);
            } catch (RuntimeException e) {
                log.warn("更新终端测试 #{} 失败: {}", snapshot.getId(), e.getMessage());
            }
        });
    }

    private static SipTestPhase phase(SipTestTaskEntity t) {
        return SipTestPhase.valueOf(t.getPhase());
    }

    private static void setPhase(SipTestTaskEntity t, SipTestPhase phase) {
        t.setPhase(phase.name());
    }

    /** 只向前推进阶段：A、B 两条腿的事件可能交错到达。 */
    private static void advance(SipTestTaskEntity t, SipTestPhase phase) {
        if (phase(t).ordinal() < phase.ordinal()) {
            setPhase(t, phase);
        }
    }

    static SipTestTaskEntity copy(SipTestTaskEntity source) {
        SipTestTaskEntity target = new SipTestTaskEntity();
        BeanUtils.copyProperties(source, target);
        return target;
    }

    @PreDestroy
    public void shutdown() {
        channels.values().forEach(ch -> ch.conn.close());
        writer.shutdown();
        try {
            writer.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private static final class NodeChannel {
        ChannelEventConnection conn;
        volatile boolean everReady;
        volatile Instant idleSince;
    }

    /** 进行中的任务。字段由 synchronized(this) 保护（verifying 除外）。 */
    private static final class Active {
        final SipTestTaskEntity task;
        final long nodeId;
        final SipTestType type;
        final Instant deadline;
        final Set<String> killed = new HashSet<>();
        boolean aSeen;
        boolean bSeen;
        boolean aEnded;
        boolean bEnded;
        boolean ended;
        String aDisposition;
        String bDisposition;
        Instant aHangupAt;
        Instant bHangupAt;
        boolean playbackDone;
        String playbackError;
        String bridgeFailure;
        String jobError;
        Instant jobErrorAt;
        boolean timeoutKill;
        Instant timeoutKillAt;
        volatile boolean verifying;

        Active(SipTestTaskEntity task) {
            this.task = task;
            this.nodeId = task.getNodeId();
            this.type = SipTestType.valueOf(task.getTestType());
            long limit = task.getRingTimeoutA() + (task.getRingTimeoutB() == null ? 0 : task.getRingTimeoutB())
                    + task.getMaxDurationSec();
            this.deadline = task.getStartedAt().atZone(ZoneId.systemDefault()).toInstant()
                    .plusSeconds(limit).plus(GRACE);
        }

        List<String> uuids() {
            List<String> list = new ArrayList<>(2);
            list.add(task.getUuidA());
            if (task.getUuidB() != null) {
                list.add(task.getUuidB());
            }
            return list;
        }

        /** 尚未收到挂断事件的 Channel。 */
        List<String> liveUuids() {
            List<String> list = new ArrayList<>(2);
            if (!aEnded) {
                list.add(task.getUuidA());
            }
            if (task.getUuidB() != null && !bEnded) {
                list.add(task.getUuidB());
            }
            return list;
        }

        synchronized List<String> liveUuidsSnapshot() {
            return liveUuids().stream().filter(Objects::nonNull).toList();
        }
    }

    /** 测试辅助：等待写入线程处理完已提交的写库任务。 */
    void flush() {
        CompletableFuture.runAsync(() -> { }, writer).join();
    }
}
