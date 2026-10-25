package io.github.xxd763795151.fsconsole.trace;

import io.github.xxd763795151.esl.event.EslEvent;
import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.Validators;
import io.github.xxd763795151.fsconsole.esl.CommandRequest;
import io.github.xxd763795151.fsconsole.esl.CommandResult;
import io.github.xxd763795151.fsconsole.esl.EslCommandGateway;
import io.github.xxd763795151.fsconsole.esl.NodeConnectionManager;
import io.github.xxd763795151.fsconsole.esl.TraceEventConnection;
import io.github.xxd763795151.fsconsole.node.dto.NodeChangedEvent;
import io.github.xxd763795151.fsconsole.node.dto.NodeInfo;
import io.github.xxd763795151.fsconsole.security.LoginUser;
import io.github.xxd763795151.fsconsole.system.audit.AuditContext;
import io.github.xxd763795151.fsconsole.system.audit.Audited;
import io.github.xxd763795151.fsconsole.system.setting.Setting;
import io.github.xxd763795151.fsconsole.system.setting.SettingsService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 通话追踪：按需为节点建立一条追踪事件连接（多个会话共享），按会话登记 ESL 过滤条件
 * （Unique-ID / Channel-Call-UUID / 主被叫号码，过滤值引用计数），只接收匹配的 Channel 生命周期事件。
 * 会话限时、事件数有上限、仅保存在内存；无活动会话时释放连接。只能看到会话开始之后平台实际收到的事件，
 * 不能查询平台启动前或追踪开始前的历史事件。
 */
@Service
public class ChannelTraceService {

    private static final Logger log = LoggerFactory.getLogger(ChannelTraceService.class);
    private static final Duration RELEASE_GRACE = Duration.ofSeconds(30);

    private final NodeConnectionManager connections;
    private final EslCommandGateway gateway;
    private final SettingsService settings;
    private final Map<Long, ChannelTraceSession> sessions = new ConcurrentHashMap<>();
    private final Map<Long, NodeTrace> nodes = new ConcurrentHashMap<>();
    private final AtomicLong ids = new AtomicLong();

    public ChannelTraceService(NodeConnectionManager connections, EslCommandGateway gateway, SettingsService settings) {
        this.connections = connections;
        this.gateway = gateway;
        this.settings = settings;
    }

    public record StartRequest(String uuid, String callerNumber, String destinationNumber, Integer durationMin) {
    }

    public record SessionView(long id, long nodeId, String nodeName, String username, String uuid, String callerNumber,
                              String destinationNumber, Instant startedAt, Instant until, Instant endedAt,
                              String endReason, boolean active, int eventCount, long evicted, long dropped,
                              boolean incomplete, boolean connected, List<String> followed, List<String> notes) {
    }

    /**
     * @param nextSeq 下次轮询使用的 afterSeq
     */
    public record EventPage(SessionView session, List<TraceEventView> events, long nextSeq) {
    }

    /**
     * 单节点共享的追踪连接与过滤引用计数。字段由 synchronized(this) 保护。
     * ESL 客户端只在过滤命令成功后记录并在重连时重放；连接未就绪时下发失败的过滤记入 unsent，就绪后补发。
     */
    private final class NodeTrace {
        final long nodeId;
        final TraceEventConnection connection;
        final Map<String, Integer> filterRefs = new HashMap<>();
        final Set<String> unsent = new java.util.HashSet<>();
        volatile boolean ready;
        Instant releaseAt;

        NodeTrace(long nodeId) {
            this.nodeId = nodeId;
            this.connection = connections.openTraceEvents(nodeId, e -> onEvent(nodeId, e), () -> onDropped(nodeId),
                    r -> onReady(nodeId, r));
        }

        synchronized void addFilter(String header, String value) {
            String key = header + "|" + value;
            int n = filterRefs.merge(key, 1, Integer::sum);
            if (n == 1) {
                send(header, value);
            }
        }

        private void send(String header, String value) {
            String key = header + "|" + value;
            connection.addFilter(header, value).whenComplete((r, e) -> {
                if (e != null) {
                    log.debug("节点 {} 添加追踪过滤 {} 失败，连接就绪后补发: {}", nodeId, key, e.getMessage());
                    synchronized (this) {
                        if (filterRefs.containsKey(key)) {
                            unsent.add(key);
                        }
                    }
                }
            });
        }

        synchronized void resendUnsent() {
            List<String> keys = new ArrayList<>(unsent);
            unsent.clear();
            for (String key : keys) {
                int sep = key.indexOf('|');
                send(key.substring(0, sep), key.substring(sep + 1));
            }
        }

        synchronized void removeFilter(String header, String value) {
            String key = header + "|" + value;
            Integer n = filterRefs.get(key);
            if (n == null) {
                return;
            }
            if (n <= 1) {
                filterRefs.remove(key);
                if (!unsent.remove(key)) {
                    connection.removeFilter(header, value).exceptionally(e -> null);
                }
            } else {
                filterRefs.put(key, n - 1);
            }
        }
    }

    // ------------------------------------------------------------------ start / stop

    @Audited(value = "CHANNEL_TRACE_START", node = "#node.id()")
    public SessionView start(LoginUser user, NodeInfo node, StartRequest req) {
        String uuid = trimToNull(req.uuid());
        String caller = trimToNull(req.callerNumber());
        String dest = trimToNull(req.destinationNumber());
        if (uuid == null && caller == null && dest == null) {
            throw BizException.badRequest("请填写 Channel UUID，或主叫 / 被叫号码");
        }
        if (uuid != null) {
            Validators.uuid(uuid);
            if (caller != null || dest != null) {
                throw BizException.badRequest("按 UUID 追踪时不能同时填写号码");
            }
        }
        if (caller != null) {
            Validators.require(Validators.TRACE_NUMBER, caller, "主叫号码");
        }
        if (dest != null) {
            Validators.require(Validators.TRACE_NUMBER, dest, "被叫号码");
        }
        int maxMin = settings.intValue(Setting.CHANNEL_TRACE_MAX_MINUTES);
        int minutes = req.durationMin() == null ? settings.intValue(Setting.CHANNEL_TRACE_DEFAULT_MINUTES) : req.durationMin();
        if (minutes < 1 || minutes > maxMin) {
            throw BizException.badRequest("追踪时长范围为 1 ~ " + maxMin + " 分钟");
        }
        if (uuid != null) {
            // 只能追踪仍在进行的通话（已结束的通话没有可采集的事件）
            CommandResult r = gateway.executeSync(CommandRequest.api(node.id(), "uuid_exists " + uuid).build());
            if (!"true".equalsIgnoreCase(r.text())) {
                throw BizException.notFound("Channel 不存在或已结束；平台无法查询追踪开始前的历史事件");
            }
        }
        AuditContext.target(uuid != null ? uuid : "主叫=" + (caller == null ? "*" : caller) + " 被叫=" + (dest == null ? "*" : dest));
        ChannelTraceSession session;
        NodeTrace nt;
        synchronized (this) {
            long active = sessions.values().stream().filter(ChannelTraceSession::active).count();
            long activeOnNode = sessions.values().stream().filter(s -> s.active() && s.nodeId == node.id()).count();
            if (active >= settings.intValue(Setting.CHANNEL_TRACE_MAX_SESSIONS)) {
                throw new BizException(HttpStatus.TOO_MANY_REQUESTS, "同时进行的通话追踪已达全局上限");
            }
            if (activeOnNode >= settings.intValue(Setting.CHANNEL_TRACE_MAX_SESSIONS_PER_NODE)) {
                throw new BizException(HttpStatus.TOO_MANY_REQUESTS, "节点 " + node.name() + " 同时进行的通话追踪已达上限");
            }
            nt = nodes.computeIfAbsent(node.id(), NodeTrace::new);
            synchronized (nt) {
                nt.releaseAt = null;
            }
            session = new ChannelTraceSession(ids.incrementAndGet(), node.id(), node.name(), user.getId(),
                    user.getUsername(), uuid, caller, dest, Instant.now().plus(Duration.ofMinutes(minutes)),
                    settings.intValue(Setting.CHANNEL_TRACE_MAX_EVENTS), settings.intValue(Setting.CHANNEL_TRACE_MAX_CHANNELS));
            if (uuid != null) {
                session.follow(uuid);
            }
            sessions.put(session.id, session);
        }
        // 先等待连接就绪再登记过滤（未就绪时下发会失败；失败的过滤在连接就绪后补发）
        try {
            nt.connection.connected().get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            synchronized (session) {
                session.incomplete = true;
                session.notes.add("追踪事件连接尚未就绪，连接建立前的事件会缺失");
            }
        }
        nt.ready = nt.connection.isReady();
        for (String[] f : filters(session)) {
            nt.addFilter(f[0], f[1]);
        }
        AuditContext.result("追踪 #" + session.id + "，" + minutes + " 分钟");
        return view(session);
    }

    /** 会话开始时登记的过滤条件；跟随到的 Channel 另行登记。 */
    private static List<String[]> filters(ChannelTraceSession s) {
        List<String[]> list = new ArrayList<>();
        if (s.uuid != null) {
            list.add(new String[]{"Unique-ID", s.uuid});
            list.add(new String[]{"Channel-Call-UUID", s.uuid});
        }
        if (s.callerNumber != null) {
            list.add(new String[]{"Caller-Caller-ID-Number", s.callerNumber});
        }
        if (s.destinationNumber != null) {
            list.add(new String[]{"Caller-Destination-Number", s.destinationNumber});
        }
        return list;
    }

    @Audited(value = "CHANNEL_TRACE_STOP", target = "'#' + #id")
    public SessionView stop(long id, String reason) {
        ChannelTraceSession s = load(id);
        end(s, reason == null ? "手动停止" : reason);
        return view(s);
    }

    public SessionView extend(long id, int minutes) {
        ChannelTraceSession s = load(id);
        int maxMin = settings.intValue(Setting.CHANNEL_TRACE_MAX_MINUTES);
        synchronized (s) {
            if (!s.active()) {
                throw BizException.conflict("追踪已结束");
            }
            Instant limit = s.startedAt.plus(Duration.ofMinutes(maxMin));
            Instant wanted = Instant.now().plus(Duration.ofMinutes(Math.max(1, minutes)));
            s.until = wanted.isAfter(limit) ? limit : wanted;
        }
        return view(s);
    }

    private void end(ChannelTraceSession s, String reason) {
        List<String[]> release;
        synchronized (s) {
            if (!s.active()) {
                return;
            }
            s.endedAt = Instant.now();
            s.endReason = reason;
            release = new ArrayList<>(filters(s));
            for (String f : s.followed) {
                // 按 UUID 追踪时，起始 UUID 的过滤已包含在 filters(s) 中，不能重复释放
                if (!f.equals(s.uuid)) {
                    release.add(new String[]{"Unique-ID", f});
                    release.add(new String[]{"Channel-Call-UUID", f});
                }
            }
        }
        NodeTrace nt = nodes.get(s.nodeId);
        if (nt != null) {
            for (String[] f : release) {
                nt.removeFilter(f[0], f[1]);
            }
            boolean anyActive = sessions.values().stream().anyMatch(x -> x.active() && x.nodeId == s.nodeId);
            if (!anyActive) {
                synchronized (nt) {
                    nt.releaseAt = Instant.now().plus(RELEASE_GRACE);
                }
            }
        }
    }

    // ------------------------------------------------------------------ queries

    public List<SessionView> list(Set<Long> accessibleNodes) {
        return sessions.values().stream()
                .filter(s -> accessibleNodes == null || accessibleNodes.contains(s.nodeId))
                .sorted(Comparator.comparingLong((ChannelTraceSession s) -> s.id).reversed())
                .map(this::view).toList();
    }

    public long nodeOf(long id) {
        return load(id).nodeId;
    }

    public EventPage events(long id, long afterSeq, int limit) {
        ChannelTraceSession s = load(id);
        List<TraceEventView> list;
        synchronized (s) {
            list = s.events.stream().filter(e -> e.seq() > afterSeq).limit(Math.max(1, Math.min(limit, 500))).toList();
        }
        long next = list.isEmpty() ? afterSeq : list.getLast().seq();
        return new EventPage(view(s), list, next);
    }

    /** 平台已采集到的指定 Channel 的事件（来自仍在内存中的追踪会话），供通话诊断使用。 */
    public List<TraceEventView> eventsOf(long nodeId, String uuid) {
        List<TraceEventView> result = new ArrayList<>();
        for (ChannelTraceSession s : sessions.values()) {
            if (s.nodeId != nodeId) {
                continue;
            }
            synchronized (s) {
                s.events.stream().filter(e -> uuid.equals(e.uniqueId()) || uuid.equals(e.callUuid())
                        || uuid.equals(e.otherLegUuid())).forEach(result::add);
            }
        }
        result.sort(Comparator.comparing(TraceEventView::receivedAt));
        // 多个会话可能采集到同一事件，按事件名 + Channel + 事件时间去重
        List<TraceEventView> unique = new ArrayList<>();
        Set<String> seen = new java.util.HashSet<>();
        for (TraceEventView e : result) {
            if (seen.add(e.eventName() + "|" + e.uniqueId() + "|" + e.eventTime() + "|" + e.receivedAt().toEpochMilli() / 100)) {
                unique.add(e);
            }
        }
        return unique;
    }

    private ChannelTraceSession load(long id) {
        ChannelTraceSession s = sessions.get(id);
        if (s == null) {
            throw BizException.notFound("追踪会话不存在或已过期");
        }
        return s;
    }

    private SessionView view(ChannelTraceSession s) {
        NodeTrace nt = nodes.get(s.nodeId);
        synchronized (s) {
            return new SessionView(s.id, s.nodeId, s.nodeName, s.username, s.uuid, s.callerNumber, s.destinationNumber,
                    s.startedAt, s.until, s.endedAt, s.endReason, s.active(), s.events.size(), s.evicted, s.dropped,
                    s.incomplete, nt != null && nt.ready, List.copyOf(s.followed), List.copyOf(s.notes));
        }
    }

    // ------------------------------------------------------------------ events (ESL worker thread)

    private void onEvent(long nodeId, EslEvent e) {
        String uniqueId = e.header("Unique-ID");
        String callUuid = e.header("Channel-Call-UUID");
        String caller = e.header("Caller-Caller-ID-Number");
        String dest = e.header("Caller-Destination-Number");
        String otherLeg = e.header("Other-Leg-Unique-ID");
        int maxChars = settings.intValue(Setting.CHANNEL_TRACE_MAX_EVENT_CHARS);
        NodeTrace nt = nodes.get(nodeId);
        for (ChannelTraceSession s : sessions.values()) {
            if (s.nodeId != nodeId) {
                continue;
            }
            List<String> newlyFollowed;
            boolean allDestroyed = false;
            synchronized (s) {
                newlyFollowed = s.active() ? s.accept(uniqueId, callUuid, caller, dest, otherLeg) : null;
                if (newlyFollowed == null) {
                    continue;
                }
                s.add(TraceEventView.of(s.nextSeq(), e, maxChars));
                if ("CHANNEL_DESTROY".equals(e.name()) && uniqueId != null) {
                    s.destroyed.add(uniqueId);
                    allDestroyed = s.uuid != null && s.destroyed.containsAll(s.followed);
                }
            }
            if (nt != null) {
                for (String f : newlyFollowed) {
                    nt.addFilter("Unique-ID", f);
                    nt.addFilter("Channel-Call-UUID", f);
                }
            }
            if (allDestroyed) {
                // 按 UUID 追踪的通话各条腿均已销毁：自动结束会话
                end(s, "通话已结束");
            }
        }
    }

    private void onDropped(long nodeId) {
        sessions.values().forEach(s -> {
            if (s.nodeId == nodeId && s.active()) {
                synchronized (s) {
                    s.dropped++;
                    if (!s.incomplete) {
                        s.incomplete = true;
                        s.notes.add("事件积压被丢弃，追踪结果不完整");
                    }
                }
            }
        });
    }

    private void onReady(long nodeId, boolean ready) {
        NodeTrace nt = nodes.get(nodeId);
        if (nt != null) {
            boolean was = nt.ready;
            nt.ready = ready;
            if (ready && !was) {
                nt.resendUnsent();
            }
            if (was && !ready) {
                sessions.values().forEach(s -> {
                    if (s.nodeId == nodeId && s.active()) {
                        synchronized (s) {
                            s.incomplete = true;
                            s.notes.add("追踪连接曾中断（" + Instant.now() + "），中断期间的事件缺失");
                        }
                    }
                });
            }
        }
    }

    // ------------------------------------------------------------------ lifecycle

    /** 到期结束会话、清理过期会话、释放无人使用的连接。 */
    @Scheduled(fixedDelay = 5000)
    public void sweep() {
        Instant now = Instant.now();
        Duration retain = Duration.ofMinutes(settings.intValue(Setting.CHANNEL_TRACE_RETAIN_MINUTES));
        for (ChannelTraceSession s : List.copyOf(sessions.values())) {
            if (s.active() && now.isAfter(s.until)) {
                end(s, "已到追踪时长，自动停止");
            } else if (!s.active() && s.endedAt.plus(retain).isBefore(now)) {
                sessions.remove(s.id);
            }
        }
        nodes.forEach((nodeId, nt) -> {
            boolean release;
            synchronized (nt) {
                release = nt.releaseAt != null && now.isAfter(nt.releaseAt)
                        && sessions.values().stream().noneMatch(s -> s.active() && s.nodeId == nodeId);
            }
            if (release && nodes.remove(nodeId, nt)) {
                nt.connection.close();
            }
        });
    }

    @EventListener
    public void onNodeChanged(NodeChangedEvent event) {
        if (event.kind() == NodeChangedEvent.Kind.DELETED || event.connectionChanged()) {
            String reason = event.kind() == NodeChangedEvent.Kind.DELETED ? "节点已删除" : "节点连接参数已变更";
            sessions.values().stream().filter(s -> s.nodeId == event.nodeId()).forEach(s -> end(s, reason));
            NodeTrace nt = nodes.remove(event.nodeId());
            if (nt != null) {
                nt.connection.close();
            }
            if (event.kind() == NodeChangedEvent.Kind.DELETED) {
                sessions.values().removeIf(s -> s.nodeId == event.nodeId());
            }
        }
    }

    @PreDestroy
    public void shutdown() {
        nodes.values().forEach(nt -> nt.connection.close());
        nodes.clear();
    }

    private static String trimToNull(String s) {
        return StringUtils.hasText(s) ? s.trim() : null;
    }
}
