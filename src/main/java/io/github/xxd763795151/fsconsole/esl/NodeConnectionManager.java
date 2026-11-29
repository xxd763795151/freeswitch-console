package io.github.xxd763795151.fsconsole.esl;

import io.github.xxd763795151.esl.command.ApiResponse;
import io.github.xxd763795151.esl.command.EslCommand;
import io.github.xxd763795151.esl.command.LogLevel;
import io.github.xxd763795151.esl.event.EslEvent;
import io.github.xxd763795151.esl.event.LogListener;
import io.github.xxd763795151.esl.inbound.InboundClient;
import io.github.xxd763795151.esl.metrics.EslMetrics;
import io.github.xxd763795151.esl.protocol.EslMessage;
import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.config.FsConsoleProperties;
import io.github.xxd763795151.fsconsole.node.dto.NodeChangedEvent;
import io.github.xxd763795151.fsconsole.node.dto.NodeInfo;
import io.github.xxd763795151.fsconsole.node.entity.NodeConnLogEntity;
import io.github.xxd763795151.fsconsole.node.mapper.NodeConnLogMapper;
import io.github.xxd763795151.fsconsole.node.service.NodeDirectory;
import io.github.xxd763795151.fsconsole.node.service.NodeService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

/**
 * 节点 ESL 连接的唯一管理者。业务模块不直接持有 InboundClient：
 * 命令通过 EslCommandGateway 执行，日志通过 {@link #openLog} 获取受控的连接句柄。
 */
@Component
public class NodeConnectionManager implements NodeSession.Callbacks, EslTransport {

    private static final Logger log = LoggerFactory.getLogger(NodeConnectionManager.class);

    private final Map<Long, NodeSession> sessions = new ConcurrentHashMap<>();
    private final EslClientFactory factory;
    private final NodeDirectory directory;
    private final NodeService nodeService;
    private final NodeConnLogMapper connLogMapper;
    private final ApplicationEventPublisher publisher;
    private final FsConsoleProperties properties;
    private final ObjectProvider<NodeEventListener> eventListeners;
    private final ObjectProvider<BackgroundJobListener> jobListeners;
    private final ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor(
            Thread.ofPlatform().name("esl-conn-scheduler").daemon(true).factory());
    /** 连接状态记录异步写库，队列满时丢弃最旧记录，避免数据库慢拖住 ESL 线程。 */
    private final ThreadPoolExecutor connLogWriter = new ThreadPoolExecutor(1, 1, 0, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(1000), Thread.ofPlatform().name("conn-log-writer").daemon(true).factory(),
            new ThreadPoolExecutor.DiscardOldestPolicy());
    private volatile List<NodeEventListener> eventListenerCache;
    private volatile List<BackgroundJobListener> jobListenerCache;
    private volatile boolean shuttingDown;

    public NodeConnectionManager(EslClientFactory factory, NodeDirectory directory, NodeService nodeService,
                                 NodeConnLogMapper connLogMapper, ApplicationEventPublisher publisher,
                                 FsConsoleProperties properties, ObjectProvider<NodeEventListener> eventListeners,
                                 ObjectProvider<BackgroundJobListener> jobListeners) {
        this.factory = factory;
        this.directory = directory;
        this.nodeService = nodeService;
        this.connLogMapper = connLogMapper;
        this.publisher = publisher;
        this.properties = properties;
        this.eventListeners = eventListeners;
        this.jobListeners = jobListeners;
    }

    /** 应用就绪后错峰建立所有启用节点的连接。 */
    @EventListener(ApplicationReadyEvent.class)
    @Order(10)
    public void startAll() {
        long stagger = properties.esl().startupStagger().toMillis();
        long delay = 0;
        for (NodeInfo node : directory.all()) {
            if (!node.enabled()) {
                continue;
            }
            long nodeId = node.id();
            scheduler.schedule(() -> safeOpen(nodeId), delay, TimeUnit.MILLISECONDS);
            delay += stagger;
        }
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onNodeChanged(NodeChangedEvent event) {
        long nodeId = event.nodeId();
        switch (event.kind()) {
            case CREATED -> safeOpen(nodeId);
            case DELETED -> close(nodeId, NodeConnState.DISABLED, "节点已删除", true);
            case UPDATED -> {
                NodeInfo node = directory.find(nodeId).orElse(null);
                if (node == null) {
                    return;
                }
                if (!node.enabled()) {
                    close(nodeId, NodeConnState.DISABLED, "节点已禁用", false);
                } else if (event.connectionChanged() || !sessions.containsKey(nodeId)) {
                    NodeSession existing = sessions.get(nodeId);
                    if (existing == null) {
                        safeOpen(nodeId);
                    } else {
                        existing.restart(endpointOf(node), "连接参数变更，重建连接");
                    }
                }
            }
        }
    }

    private void safeOpen(long nodeId) {
        try {
            open(nodeId);
        } catch (RuntimeException e) {
            log.error("节点 {} 建立连接失败: {}", nodeId, e.getMessage());
        }
    }

    private void open(long nodeId) {
        if (shuttingDown) {
            return;
        }
        NodeInfo node = directory.find(nodeId).orElse(null);
        if (node == null || !node.enabled()) {
            return;
        }
        NodeSession session = sessions.computeIfAbsent(nodeId, id -> new NodeSession(endpointOf(node), factory, this));
        session.start();
    }

    private NodeEndpoint endpointOf(NodeInfo node) {
        return new NodeEndpoint(node.id(), node.name(), node.host(), node.port(), nodeService.eslPassword(node.id()),
                Duration.ofMillis(node.connectTimeoutMs()), Duration.ofMillis(node.commandTimeoutMs()));
    }

    private void close(long nodeId, NodeConnState finalState, String reason, boolean remove) {
        NodeSession session = remove ? sessions.remove(nodeId) : sessions.get(nodeId);
        if (session != null) {
            session.stop(finalState, reason);
        }
        if (remove) {
            publisher.publishEvent(new NodeStateChangedEvent(nodeId, null, NodeConnState.DISABLED, reason, Instant.now()));
        }
    }

    /** 手动重连：重新读取配置与密码，重建连接（认证失败状态也会重试一次）。 */
    public void reconnect(long nodeId) {
        NodeInfo node = directory.find(nodeId).orElseThrow(() -> BizException.notFound("节点不存在"));
        if (!node.enabled()) {
            throw BizException.badRequest("节点已禁用，请先启用节点");
        }
        NodeSession session = sessions.get(nodeId);
        if (session == null) {
            open(nodeId);
        } else {
            session.restart(endpointOf(node), "手动重连");
        }
    }

    /** 手动断开：关闭连接且不自动重连，直到手动重连或修改配置。 */
    public void disconnect(long nodeId) {
        NodeSession session = sessions.get(nodeId);
        if (session == null) {
            throw BizException.badRequest("节点当前没有连接");
        }
        session.stop(NodeConnState.OFFLINE, "手动断开");
    }

    public NodeConnectionInfo info(long nodeId) {
        NodeSession s = sessions.get(nodeId);
        if (s == null) {
            return NodeConnectionInfo.disabled(nodeId);
        }
        return new NodeConnectionInfo(nodeId, s.state(), s.eventOnline(), s.lastError(), s.lastErrorAt(),
                s.lastConnectedAt(), s.stateSince(), s.reconnectCount());
    }

    public boolean isOnline(long nodeId) {
        NodeSession s = sessions.get(nodeId);
        return s != null && s.isReady();
    }

    Optional<NodeSession> session(long nodeId) {
        return Optional.ofNullable(sessions.get(nodeId));
    }

    // ------------------------------------------------------------------ EslTransport

    @Override
    public boolean hasSession(long nodeId) {
        return sessions.containsKey(nodeId);
    }

    @Override
    public boolean isReady(long nodeId) {
        return isOnline(nodeId);
    }

    @Override
    public String describeState(long nodeId) {
        NodeSession s = sessions.get(nodeId);
        if (s == null) {
            return directory.find(nodeId).map(n -> n.enabled() ? "未连接" : "已禁用").orElse("不存在");
        }
        return switch (s.state()) {
            case CONNECTING -> "连接中";
            case ONLINE -> "在线";
            case RECONNECTING -> "重连中";
            case OFFLINE -> "离线";
            case AUTH_FAILED -> "认证失败";
            case DISABLED -> "已禁用";
        };
    }

    @Override
    public CompletableFuture<ApiResponse> api(long nodeId, String commandLine) {
        NodeSession s = sessions.get(nodeId);
        return s == null ? CompletableFuture.failedFuture(new IllegalStateException("节点未连接")) : s.api(commandLine);
    }

    @Override
    public CompletableFuture<EslMessage> send(long nodeId, EslCommand command) {
        NodeSession s = sessions.get(nodeId);
        return s == null ? CompletableFuture.failedFuture(new IllegalStateException("节点未连接")) : s.send(command);
    }

    /**
     * 打开日志订阅连接。调用方负责在不需要时关闭。
     *
     * @param onDropped 积压丢弃日志时回调
     * @param onReady   连接就绪状态变化回调
     */
    public LogConnection openLog(long nodeId, LogLevel level, LogListener listener, Runnable onDropped,
                                 Consumer<Boolean> onReady) {
        NodeInfo node = directory.find(nodeId).orElseThrow(() -> BizException.notFound("节点不存在"));
        if (!node.enabled()) {
            throw BizException.badRequest("节点已禁用");
        }
        InboundClient client = factory.logClient(endpointOf(node), level, new EslMetrics() {
            @Override
            public void eventDropped(String eventName) {
                onDropped.run();
            }
        });
        client.addLogListener(listener);
        client.addStateListener((from, to, cause) -> onReady.accept(client.isReady()));
        client.connect().exceptionally(e -> {
            log.warn("节点 {} 日志连接失败: {}", node.name(), NodeSession.describe(e));
            return null;
        });
        return new LogConnection(nodeId, client);
    }

    /**
     * 打开 Channel 事件连接（按 Unique-ID 过滤）。调用方负责在不需要时关闭。
     *
     * @param onEvent   事件回调（ESL worker 线程，不得阻塞）
     * @param onDropped 积压丢弃事件时回调
     * @param onReady   连接就绪状态变化回调（断开期间的事件会丢失）
     */
    public ChannelEventConnection openChannelEvents(long nodeId, Consumer<EslEvent> onEvent, Runnable onDropped,
                                                    Consumer<Boolean> onReady) {
        NodeInfo node = directory.find(nodeId).orElseThrow(() -> BizException.notFound("节点不存在"));
        if (!node.enabled()) {
            throw BizException.badRequest("节点已禁用");
        }
        InboundClient client = factory.channelEventClient(endpointOf(node), new EslMetrics() {
            @Override
            public void eventDropped(String eventName) {
                onDropped.run();
            }
        });
        client.addEventListener(onEvent::accept);
        client.addStateListener((from, to, cause) -> onReady.accept(client.isReady()));
        CompletableFuture<Void> connected = client.connect();
        connected.exceptionally(e -> {
            log.warn("节点 {} Channel 事件连接失败: {}", node.name(), NodeSession.describe(e));
            return null;
        });
        return new ChannelEventConnection(nodeId, client, connected);
    }

    /**
     * 打开通话追踪事件连接（带哨兵过滤）。调用方负责登记过滤条件并在不需要时关闭。
     *
     * @param onEvent   事件回调（ESL worker 线程，顺序调用，不得阻塞）
     * @param onDropped 积压丢弃事件时回调
     * @param onReady   连接就绪状态变化回调（断开期间的事件会丢失）
     */
    public TraceEventConnection openTraceEvents(long nodeId, Consumer<EslEvent> onEvent, Runnable onDropped,
                                                Consumer<Boolean> onReady) {
        NodeInfo node = directory.find(nodeId).orElseThrow(() -> BizException.notFound("节点不存在"));
        if (!node.enabled()) {
            throw BizException.badRequest("节点已禁用");
        }
        InboundClient client = factory.traceEventClient(endpointOf(node), new EslMetrics() {
            @Override
            public void eventDropped(String eventName) {
                onDropped.run();
            }
        });
        client.addEventListener(onEvent::accept);
        client.addStateListener((from, to, cause) -> onReady.accept(client.isReady()));
        CompletableFuture<Void> connected = client.connect();
        connected.exceptionally(e -> {
            log.warn("节点 {} 追踪事件连接失败: {}", node.name(), NodeSession.describe(e));
            return null;
        });
        return new TraceEventConnection(nodeId, client, connected);
    }

    /**
     * 打开 SIP Trace 捕获连接（DEBUG 级别日志）。调用方负责在不需要时关闭。
     */
    public LogConnection openSipTraceLog(long nodeId, LogListener listener, Runnable onDropped, Consumer<Boolean> onReady) {
        NodeInfo node = directory.find(nodeId).orElseThrow(() -> BizException.notFound("节点不存在"));
        if (!node.enabled()) {
            throw BizException.badRequest("节点已禁用");
        }
        InboundClient client = factory.sipTraceLogClient(endpointOf(node), new EslMetrics() {
            @Override
            public void eventDropped(String eventName) {
                onDropped.run();
            }
        });
        client.addLogListener(listener);
        client.addStateListener((from, to, cause) -> onReady.accept(client.isReady()));
        client.connect().exceptionally(e -> {
            log.warn("节点 {} SIP Trace 日志连接失败: {}", node.name(), NodeSession.describe(e));
            return null;
        });
        return new LogConnection(nodeId, client);
    }

    // ------------------------------------------------------------------ callbacks

    @Override
    public void onStateChanged(NodeSession session, NodeConnState from, NodeConnState to, String message) {
        long nodeId = session.nodeId();
        Instant now = Instant.now();
        if (!shuttingDown) {
            connLogWriter.execute(() -> writeConnLog(nodeId, from, to, message, now));
        }
        publisher.publishEvent(new NodeStateChangedEvent(nodeId, from, to, message, now));
    }

    private void writeConnLog(long nodeId, NodeConnState from, NodeConnState to, String message, Instant at) {
        if (directory.find(nodeId).isEmpty()) {
            return;
        }
        try {
            NodeConnLogEntity entity = new NodeConnLogEntity();
            entity.setNodeId(nodeId);
            entity.setFromState(from == null ? null : from.name());
            entity.setToState(to.name());
            entity.setMessage(message == null ? null : message.substring(0, Math.min(500, message.length())));
            entity.setCreatedAt(LocalDateTime.ofInstant(at, ZoneId.systemDefault()));
            connLogMapper.insert(entity);
        } catch (RuntimeException e) {
            log.warn("写入连接状态记录失败: {}", e.getMessage());
        }
    }

    @Override
    public void onEvent(NodeSession session, EslEvent event) {
        for (NodeEventListener l : eventListeners()) {
            try {
                l.onNodeEvent(session.nodeId(), event);
            } catch (RuntimeException e) {
                log.debug("事件监听异常: {}", e.getMessage());
            }
        }
    }

    @Override
    public void onBackgroundJob(NodeSession session, EslEvent event) {
        for (BackgroundJobListener l : jobListeners()) {
            try {
                l.onBackgroundJob(session.nodeId(), event);
            } catch (RuntimeException e) {
                log.debug("后台任务监听异常: {}", e.getMessage());
            }
        }
    }

    @Override
    public void onEventsDropped(NodeSession session, String eventName) {
        for (NodeEventListener l : eventListeners()) {
            l.onEventsDropped(session.nodeId());
        }
    }

    private List<NodeEventListener> eventListeners() {
        List<NodeEventListener> list = eventListenerCache;
        if (list == null) {
            list = new ArrayList<>(eventListeners.orderedStream().toList());
            eventListenerCache = list;
        }
        return list;
    }

    private List<BackgroundJobListener> jobListeners() {
        List<BackgroundJobListener> list = jobListenerCache;
        if (list == null) {
            list = new ArrayList<>(jobListeners.orderedStream().toList());
            jobListenerCache = list;
        }
        return list;
    }

    /** 应用退出时安全关闭全部 ESL 连接。 */
    @PreDestroy
    public void shutdown() {
        shuttingDown = true;
        scheduler.shutdownNow();
        List<CompletableFuture<Void>> closing = new ArrayList<>();
        sessions.values().forEach(s -> closing.add(s.stop(NodeConnState.OFFLINE, "应用关闭")));
        try {
            CompletableFuture.allOf(closing.toArray(CompletableFuture[]::new)).get(5, TimeUnit.SECONDS);
        } catch (Exception e) {
            log.warn("关闭 ESL 连接超时: {}", e.getMessage());
        }
        connLogWriter.shutdown();
    }
}
