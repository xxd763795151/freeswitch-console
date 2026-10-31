package io.github.xxd763795151.fsconsole.trace;

import io.github.xxd763795151.esl.event.LogLine;
import io.github.xxd763795151.fsconsole.esl.LogConnection;
import io.github.xxd763795151.fsconsole.esl.NodeConnectionManager;

import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.IntSupplier;
import java.util.function.Predicate;

/**
 * 单节点的 SIP Trace 捕获：一条 DEBUG 级别日志连接（节点上所有 SIP Trace 会话共享），
 * 只解析 siptrace 所在日志通道的输出、令牌桶限速（超限丢弃并计数）、有界环形缓冲（超出淘汰最早的消息）。
 * 只保存在内存。字段由 synchronized(this) 保护；日志回调在 ESL 单一有序通道上调用。
 */
final class SipTraceCapture {

    /** Call-ID → Profile 的推断缓存上限。 */
    private static final int MAX_CALL_IDS = 5000;
    /** mod_sofia 以 SWITCH_CHANNEL_LOG_CLEAN 写出 siptrace（ESL Text-Channel 1，正文不带日志前缀）。 */
    private static final String TRACE_CHANNEL = "1";

    interface Listener {
        /** 新消息入缓冲（日志线程，不得阻塞）。 */
        void onMessage(long nodeId, SipMessage message);

        /**
         * 消息因限速、积压或连接中断而缺失。
         *
         * @param dropped 丢弃的消息 / 日志行数（连接中断时为 0）
         */
        void onLoss(long nodeId, String reason, int dropped);
    }

    record Settings(IntSupplier bufferMessages, IntSupplier maxMessageChars, IntSupplier maxPerSecond,
                    java.util.function.BooleanSupplier maskPhone) {
    }

    final long nodeId;
    private final NodeConnectionManager connections;
    private final Settings settings;
    private final Listener listener;
    private final ArrayDeque<SipMessage> buffer = new ArrayDeque<>();
    private final Map<String, String> callProfiles = new LinkedHashMap<>(256, 0.75f, true) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > MAX_CALL_IDS;
        }
    };
    private SipTraceParser parser;
    private LogConnection connection;
    private long seq;
    private long evicted;
    private long dropped;
    private volatile boolean connected;
    private boolean everConnected;
    /** 本端地址（ip:port）→ Profile，用于推断消息所属 Profile。 */
    private Map<String, String> endpoints = Map.of();
    /** 当前有会话的 Profile。 */
    private Set<String> tracedProfiles = Set.of();
    private Instant releaseAt;
    // 令牌桶
    private double tokens;
    private long lastRefillNanos = System.nanoTime();

    SipTraceCapture(long nodeId, NodeConnectionManager connections, Settings settings, Listener listener) {
        this.nodeId = nodeId;
        this.connections = connections;
        this.settings = settings;
        this.listener = listener;
        this.parser = new SipTraceParser(settings.maxMessageChars().getAsInt());
        this.tokens = settings.maxPerSecond().getAsInt();
    }

    /** 确保日志连接已打开（关闭后再次需要时重新打开）。 */
    synchronized void ensureOpen() {
        releaseAt = null;
        if (connection == null) {
            parser = new SipTraceParser(settings.maxMessageChars().getAsInt());
            connected = false;
            connection = connections.openSipTraceLog(nodeId, this::onLine, this::onDropped, this::onReady);
        }
    }

    synchronized boolean isOpen() {
        return connection != null;
    }

    boolean connected() {
        return connected;
    }

    synchronized void close() {
        if (connection != null) {
            connection.close();
            connection = null;
            connected = false;
        }
        flushPartial(parser.interrupt());
    }

    synchronized void scheduleRelease(Instant at) {
        if (releaseAt == null) {
            releaseAt = at;
        }
    }

    synchronized boolean releaseDue(Instant now) {
        return connection != null && releaseAt != null && now.isAfter(releaseAt);
    }

    synchronized void context(Map<String, String> endpoints, Set<String> tracedProfiles) {
        this.endpoints = Map.copyOf(endpoints);
        this.tracedProfiles = Set.copyOf(tracedProfiles);
    }

    /** 当前最大序号（会话以序号区间界定自己的消息）。 */
    synchronized long currentSeq() {
        return seq;
    }

    synchronized long evicted() {
        return evicted;
    }

    synchronized long dropped() {
        return dropped;
    }

    synchronized int size() {
        return buffer.size();
    }

    /** 缓冲中最早消息的序号；缓冲为空时为下一个序号。 */
    synchronized long oldestSeq() {
        return buffer.isEmpty() ? seq + 1 : buffer.getFirst().seq();
    }

    synchronized List<SipMessage> messages(long afterSeq, Predicate<SipMessage> filter, int limit) {
        List<SipMessage> out = new ArrayList<>();
        for (SipMessage m : buffer) {
            if (m.seq() > afterSeq && filter.test(m)) {
                out.add(m);
                if (out.size() >= limit) {
                    break;
                }
            }
        }
        return out;
    }

    /** 超过 2 秒仍未结束的消息按不完整输出。 */
    synchronized void flushStale(Instant now) {
        flushPartial(parser.flushStale(now.minusSeconds(2)));
    }

    // ------------------------------------------------------------------ ESL callbacks

    /** 处理一个 ESL 日志事件：只解析 siptrace 所在通道，其他通道的日志整条忽略。 */
    void onLine(LogLine line) {
        if (traceChannel(line.textChannel())) {
            accept(line.text());
        }
    }

    /**
     * 会话 / 普通日志（如 DEBUG 级别的 Remote SDP）只有首行带日志前缀，续行按行无法与报文正文区分，
     * 也可能插在分片输出的一行中间，因此按事件的 Text-Channel 整条排除。缺少或无法识别通道时退回按行过滤。
     */
    static boolean traceChannel(String textChannel) {
        if (textChannel == null) {
            return true;
        }
        String c = textChannel.trim();
        return TRACE_CHANNEL.equals(c) || !c.matches("\\d+");
    }

    /** 处理一条日志文本（测试可直接调用）。 */
    void accept(String text) {
        if (text == null || text.isEmpty()) {
            return;
        }
        synchronized (this) {
            for (SipTraceParser.Block b : parser.accept(text, Instant.now())) {
                add(b);
            }
        }
    }

    private void onDropped() {
        synchronized (this) {
            dropped++;
            flushPartial(parser.interrupt());
        }
        listener.onLoss(nodeId, "日志积压被丢弃，部分 SIP 消息缺失或不完整", 1);
    }

    private void onReady(boolean ready) {
        boolean lost;
        synchronized (this) {
            lost = connected && !ready;
            connected = ready;
            if (ready) {
                everConnected = true;
            } else {
                flushPartial(parser.interrupt());
            }
        }
        if (lost) {
            listener.onLoss(nodeId, "SIP Trace 日志连接曾中断，中断期间的消息缺失", 0);
        }
    }

    synchronized boolean everConnected() {
        return everConnected;
    }

    private void flushPartial(List<SipTraceParser.Block> blocks) {
        for (SipTraceParser.Block b : blocks) {
            add(b);
        }
    }

    /** 调用方持有锁。 */
    private void add(SipTraceParser.Block block) {
        if (!allowByRate()) {
            dropped++;
            listener.onLoss(nodeId, "SIP 消息超过捕获速率上限被丢弃", 1);
            return;
        }
        SipMessage.Parsed p = SipMessage.parse(block, settings.maskPhone().getAsBoolean());
        String[] inferred = inferProfile(p);
        SipMessage m = p.toMessage(++seq, inferred[0], inferred[1]);
        buffer.addLast(m);
        int max = settings.bufferMessages().getAsInt();
        while (buffer.size() > max) {
            buffer.pollFirst();
            evicted++;
        }
        listener.onMessage(nodeId, m);
    }

    /** @return {profile, source}，无法推断时为 {null, null} */
    private String[] inferProfile(SipMessage.Parsed p) {
        String profile = null;
        for (String ep : p.endpoints()) {
            String candidate = endpoints.get(ep);
            if (candidate != null) {
                if (profile != null && !profile.equals(candidate)) {
                    profile = null;
                    break;
                }
                profile = candidate;
            }
        }
        String source = null;
        if (profile != null) {
            source = "ENDPOINT";
        } else if (p.callId() != null && callProfiles.containsKey(p.callId())) {
            profile = callProfiles.get(p.callId());
            source = "CALL_ID";
        } else if (tracedProfiles.size() == 1) {
            profile = tracedProfiles.iterator().next();
            source = "ONLY_TRACED";
        }
        if (profile != null && p.callId() != null && !"ONLY_TRACED".equals(source)) {
            callProfiles.put(p.callId(), profile);
        }
        return new String[]{profile, source};
    }

    private boolean allowByRate() {
        int rate = settings.maxPerSecond().getAsInt();
        long now = System.nanoTime();
        tokens = Math.min(rate, tokens + (now - lastRefillNanos) / 1e9 * rate);
        lastRefillNanos = now;
        if (tokens >= 1) {
            tokens -= 1;
            return true;
        }
        return false;
    }
}
