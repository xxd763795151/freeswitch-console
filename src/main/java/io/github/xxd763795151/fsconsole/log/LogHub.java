package io.github.xxd763795151.fsconsole.log;

import io.github.xxd763795151.esl.command.LogLevel;
import io.github.xxd763795151.esl.event.LogLine;
import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.MaskUtils;
import io.github.xxd763795151.fsconsole.esl.CommandRequest;
import io.github.xxd763795151.fsconsole.esl.CommandResult;
import io.github.xxd763795151.fsconsole.esl.EslCommandGateway;
import io.github.xxd763795151.fsconsole.esl.LogConnection;
import io.github.xxd763795151.fsconsole.esl.NodeConnectionManager;
import io.github.xxd763795151.fsconsole.node.dto.NodeChangedEvent;
import io.github.xxd763795151.fsconsole.node.service.NodeDirectory;
import io.github.xxd763795151.fsconsole.system.setting.Setting;
import io.github.xxd763795151.fsconsole.system.setting.SettingsService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 实时日志分发。日志只在有人查看时采集：
 * 同一节点的多个查看者共享一条 ESL 日志连接（级别取所有查看者中最详细的级别），
 * 每节点有界环形缓冲、令牌桶限速（超限丢弃并提示）、单次查看自动停止、最后一个查看者离开后延迟释放连接。
 * 原始日志不持久化。
 */
@Component
public class LogHub {

    private static final Logger log = LoggerFactory.getLogger(LogHub.class);
    private static final int MAX_LINE_CHARS = 4000;
    private static final Duration RELEASE_GRACE = Duration.ofSeconds(30);
    private static final java.util.regex.Pattern CORE_LEVEL = java.util.regex.Pattern.compile("log level: (\\w+) \\[(-?\\d+)]");

    private final NodeConnectionManager connections;
    private final NodeDirectory directory;
    private final SettingsService settings;
    private final JsonMapper json;
    private final EslCommandGateway gateway;
    private final Map<Long, Stream> streams = new ConcurrentHashMap<>();

    public LogHub(NodeConnectionManager connections, NodeDirectory directory, SettingsService settings, JsonMapper json,
                  EslCommandGateway gateway) {
        this.gateway = gateway;
        this.connections = connections;
        this.directory = directory;
        this.settings = settings;
        this.json = json;
    }

    public record LogEntry(long seq, Instant time, String level, int levelNum, String file, String function,
                           int line, String uuid, String text) {
    }

    /** 订阅（调用方已校验 log:view 权限与节点范围）。 */
    public void subscribe(WsClient client, long nodeId, LogLevel level) {
        if (directory.find(nodeId).isEmpty()) {
            throw BizException.notFound("节点不存在");
        }
        Stream stream = streams.computeIfAbsent(nodeId, Stream::new);
        Instant until = Instant.now().plus(Duration.ofMinutes(settings.intValue(Setting.LOG_MAX_SESSION_MINUTES)));
        List<LogEntry> backlog;
        synchronized (stream) {
            stream.subscribers.put(client.id(), new Subscriber(client, level, until));
            stream.releaseAt = null;
            stream.ensureConnection();
            backlog = stream.buffer.stream().filter(e -> e.levelNum() <= level.level()).toList();
        }
        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("type", "log-subscribed");
        msg.put("nodeId", nodeId);
        msg.put("level", level.name());
        msg.put("autoStopAt", until);
        msg.put("connected", stream.connected);
        msg.put("backlog", backlog);
        CoreLevel core = coreLevel(nodeId);
        if (core != null) {
            msg.put("coreLogLevel", core.name());
            msg.put("coreLogLevelNum", core.level());
        }
        client.send(write(msg));
    }

    /** FreeSWITCH 核心日志级别（低于该级别的日志不会产生）。只读查询，缓存 60 秒；查询失败返回 null。 */
    private CoreLevel coreLevel(long nodeId) {
        try {
            CommandResult r = gateway.executeSync(CommandRequest.api(nodeId, "fsctl loglevel")
                    .cache(Duration.ofSeconds(60)).timeout(Duration.ofSeconds(3)).build());
            java.util.regex.Matcher m = CORE_LEVEL.matcher(r.text());
            return r.ok() && m.find() ? new CoreLevel(m.group(1), Integer.parseInt(m.group(2))) : null;
        } catch (RuntimeException e) {
            return null;
        }
    }

    private record CoreLevel(String name, int level) {
    }

    public void unsubscribe(String clientId, long nodeId) {
        Stream stream = streams.get(nodeId);
        if (stream != null) {
            synchronized (stream) {
                stream.subscribers.remove(clientId);
                stream.onSubscribersChanged();
            }
        }
    }

    public void unsubscribeAll(String clientId) {
        streams.values().forEach(s -> {
            synchronized (s) {
                if (s.subscribers.remove(clientId) != null) {
                    s.onSubscribersChanged();
                }
            }
        });
    }

    /** 每 200ms 批量下发新日志；同时处理自动停止与连接释放。 */
    @Scheduled(fixedDelay = 200)
    public void flush() {
        Instant now = Instant.now();
        for (Stream stream : streams.values()) {
            List<LogEntry> batch;
            long dropped;
            List<Subscriber> subs;
            List<Subscriber> expired = new ArrayList<>();
            boolean connected;
            synchronized (stream) {
                batch = stream.pending;
                stream.pending = new ArrayList<>();
                dropped = stream.droppedSinceFlush.getAndSet(0);
                subs = new ArrayList<>(stream.subscribers.values());
                for (Subscriber s : subs) {
                    if (!s.client.isOpen()) {
                        stream.subscribers.remove(s.client.id());
                    } else if (now.isAfter(s.until)) {
                        stream.subscribers.remove(s.client.id());
                        expired.add(s);
                    }
                }
                if (!expired.isEmpty() || subs.size() != stream.subscribers.size()) {
                    stream.onSubscribersChanged();
                }
                if (stream.releaseAt != null && now.isAfter(stream.releaseAt) && stream.subscribers.isEmpty()) {
                    stream.closeConnection();
                    streams.remove(stream.nodeId, stream);
                    continue;
                }
                connected = stream.connected;
                subs = new ArrayList<>(stream.subscribers.values());
            }
            for (Subscriber s : expired) {
                Map<String, Object> msg = new LinkedHashMap<>();
                msg.put("type", "log-stopped");
                msg.put("nodeId", stream.nodeId);
                msg.put("reason", "已达到单次查看时长上限，自动停止");
                s.client.send(write(msg));
            }
            if (batch.isEmpty() && dropped == 0 && connected == stream.lastReportedConnected) {
                continue;
            }
            stream.lastReportedConnected = connected;
            for (Subscriber s : subs) {
                List<LogEntry> lines = batch.stream().filter(e -> e.levelNum() <= s.level.level()).toList();
                if (lines.isEmpty() && dropped == 0 && !stream.connectionChanged) {
                    continue;
                }
                Map<String, Object> msg = new LinkedHashMap<>();
                msg.put("type", "log");
                msg.put("nodeId", stream.nodeId);
                msg.put("connected", connected);
                msg.put("lines", lines);
                msg.put("dropped", dropped);
                s.client.send(write(msg));
            }
            stream.connectionChanged = false;
        }
    }

    private String write(Object value) {
        return json.writeValueAsString(value);
    }

    @EventListener
    public void onNodeChanged(NodeChangedEvent event) {
        if (event.kind() == NodeChangedEvent.Kind.DELETED || event.connectionChanged()) {
            Stream stream = streams.remove(event.nodeId());
            if (stream != null) {
                synchronized (stream) {
                    stream.closeConnection();
                }
                Map<String, Object> msg = new LinkedHashMap<>();
                msg.put("type", "log-stopped");
                msg.put("nodeId", event.nodeId());
                msg.put("reason", event.kind() == NodeChangedEvent.Kind.DELETED ? "节点已删除" : "节点连接参数已变更，请重新开始查看");
                String text = write(msg);
                stream.subscribers.values().forEach(s -> s.client.send(text));
            }
        }
    }

    @PreDestroy
    public void shutdown() {
        streams.values().forEach(s -> {
            synchronized (s) {
                s.closeConnection();
            }
        });
        streams.clear();
    }

    public Map<Long, Integer> activeStreams() {
        Map<Long, Integer> result = new LinkedHashMap<>();
        streams.forEach((id, s) -> result.put(id, s.subscribers.size()));
        return result;
    }

    private record Subscriber(WsClient client, LogLevel level, Instant until) {
    }

    /** 单节点日志流。字段由 synchronized(this) 保护（onLine 除外，见注释）。 */
    private final class Stream {
        final long nodeId;
        final Map<String, Subscriber> subscribers = new LinkedHashMap<>();
        final ArrayDeque<LogEntry> buffer = new ArrayDeque<>();
        final AtomicLong seq = new AtomicLong();
        final AtomicLong droppedSinceFlush = new AtomicLong();
        List<LogEntry> pending = new ArrayList<>();
        LogConnection connection;
        LogLevel currentLevel;
        Instant releaseAt;
        volatile boolean connected;
        volatile boolean connectionChanged;
        boolean lastReportedConnected;
        // 令牌桶
        double tokens;
        long lastRefillNanos = System.nanoTime();

        Stream(long nodeId) {
            this.nodeId = nodeId;
        }

        void ensureConnection() {
            LogLevel needed = neededLevel();
            if (connection == null) {
                currentLevel = needed;
                connection = connections.openLog(nodeId, needed, this::onLine, droppedSinceFlush::incrementAndGet,
                        ready -> {
                            connected = ready;
                            connectionChanged = true;
                        });
            } else if (needed != null && needed.level() != currentLevel.level()) {
                currentLevel = needed;
                connection.setLevel(needed).exceptionally(e -> null);
            }
        }

        void onSubscribersChanged() {
            if (subscribers.isEmpty()) {
                releaseAt = Instant.now().plus(RELEASE_GRACE);
            } else {
                ensureConnection();
            }
        }

        LogLevel neededLevel() {
            LogLevel needed = LogLevel.ERR;
            for (Subscriber s : subscribers.values()) {
                if (s.level.level() > needed.level()) {
                    needed = s.level;
                }
            }
            return needed;
        }

        void closeConnection() {
            if (connection != null) {
                connection.close();
                connection = null;
                connected = false;
            }
        }

        /** ESL 日志线程（单一有序通道）调用。 */
        void onLine(LogLine line) {
            synchronized (this) {
                if (!allowByRate()) {
                    droppedSinceFlush.incrementAndGet();
                    return;
                }
                String text = line.text() == null ? "" : line.text();
                if (text.length() > MAX_LINE_CHARS) {
                    text = text.substring(0, MAX_LINE_CHARS) + "...(截断)";
                }
                text = MaskUtils.mask(text, settings.bool(Setting.LOG_MASK_PHONE));
                LogEntry entry = new LogEntry(seq.incrementAndGet(), Instant.now(), line.level().name(),
                        line.level().level(), line.file(), line.function(), line.line(), line.userData(), text);
                buffer.addLast(entry);
                int max = settings.intValue(Setting.LOG_BUFFER_LINES);
                while (buffer.size() > max) {
                    buffer.pollFirst();
                }
                if (pending.size() < max) {
                    pending.add(entry);
                } else {
                    droppedSinceFlush.incrementAndGet();
                }
            }
        }

        private boolean allowByRate() {
            int rate = settings.intValue(Setting.LOG_MAX_LINES_PER_SEC);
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
}
