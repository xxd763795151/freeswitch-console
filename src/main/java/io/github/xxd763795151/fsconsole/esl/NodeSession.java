package io.github.xxd763795151.fsconsole.esl;

import io.github.xxd763795151.esl.command.ApiResponse;
import io.github.xxd763795151.esl.command.EslCommand;
import io.github.xxd763795151.esl.connection.ConnectionState;
import io.github.xxd763795151.esl.event.EslEvent;
import io.github.xxd763795151.esl.event.EventNames;
import io.github.xxd763795151.esl.event.EventSelector;
import io.github.xxd763795151.esl.exception.AuthenticationException;
import io.github.xxd763795151.esl.exception.RudeRejectionException;
import io.github.xxd763795151.esl.inbound.InboundClient;
import io.github.xxd763795151.esl.metrics.EslMetrics;
import io.github.xxd763795151.esl.protocol.EslMessage;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.time.Duration;
import java.time.Instant;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 单个节点的 ESL 连接：命令连接 + 事件连接。重建连接时整体替换客户端，旧客户端的回调按 generation 忽略。
 * 包外只能通过 {@link NodeConnectionManager} 与 {@code EslCommandGateway} 间接使用。
 */
final class NodeSession {

    private static final Logger log = LoggerFactory.getLogger(NodeSession.class);

    interface Callbacks {
        void onStateChanged(NodeSession session, NodeConnState from, NodeConnState to, String message);

        void onEvent(NodeSession session, EslEvent event);

        void onBackgroundJob(NodeSession session, EslEvent event);

        void onEventsDropped(NodeSession session, String eventName);
    }

    private final long nodeId;
    private final EslClientFactory factory;
    private final Callbacks callbacks;
    private final AtomicLong generation = new AtomicLong();
    private final AtomicInteger reconnectCount = new AtomicInteger();

    private volatile NodeEndpoint endpoint;
    private volatile InboundClient cmd;
    private volatile InboundClient event;
    /** null 表示尚未开始连接。 */
    private volatile NodeConnState state;
    private volatile boolean eventOnline;
    private volatile String lastError;
    private volatile Instant lastErrorAt;
    private volatile Instant lastConnectedAt;
    private volatile Instant stateSince = Instant.now();

    NodeSession(NodeEndpoint endpoint, EslClientFactory factory, Callbacks callbacks) {
        this.nodeId = endpoint.nodeId();
        this.endpoint = endpoint;
        this.factory = factory;
        this.callbacks = callbacks;
    }

    long nodeId() {
        return nodeId;
    }

    NodeEndpoint endpoint() {
        return endpoint;
    }

    synchronized void start() {
        long gen = generation.incrementAndGet();
        NodeEndpoint ep = endpoint;
        InboundClient newCmd = factory.commandClient(ep);
        InboundClient newEvent = factory.eventClient(ep, new EslMetrics() {
            @Override
            public void eventDropped(String eventName) {
                if (generation.get() == gen) {
                    callbacks.onEventsDropped(NodeSession.this, eventName);
                }
            }
        });
        newCmd.addStateListener((from, to, cause) -> {
            if (generation.get() == gen) {
                onCmdState(from, to, cause);
            }
        });
        newCmd.addEventListener(EventSelector.named(EventNames.BACKGROUND_JOB), e -> {
            if (generation.get() == gen) {
                callbacks.onBackgroundJob(this, e);
            }
        });
        newEvent.addStateListener((from, to, cause) -> {
            if (generation.get() == gen) {
                eventOnline = to == ConnectionState.READY;
            }
        });
        newEvent.addEventListener(e -> {
            if (generation.get() == gen) {
                callbacks.onEvent(this, e);
            }
        });
        this.cmd = newCmd;
        this.event = newEvent;
        transition(NodeConnState.CONNECTING, "开始连接 " + ep.host() + ":" + ep.port());
        newCmd.connect().whenComplete((ok, err) -> {
            if (err != null && generation.get() == gen) {
                onCmdState(ConnectionState.CONNECTING, ConnectionState.CLOSED, unwrap(err));
            }
        });
        // 事件连接失败不影响命令连接；认证失败等终态由命令连接负责报告
        newEvent.connect().exceptionally(err -> null);
    }

    /** 关闭当前连接，不再自动重连。 */
    synchronized CompletableFuture<Void> stop(NodeConnState finalState, String reason) {
        generation.incrementAndGet();
        InboundClient oldCmd = cmd;
        InboundClient oldEvent = event;
        cmd = null;
        event = null;
        eventOnline = false;
        transition(finalState, reason);
        return CompletableFuture.allOf(closeQuietly(oldCmd), closeQuietly(oldEvent));
    }

    /** 使用新参数重建连接。 */
    synchronized CompletableFuture<Void> restart(NodeEndpoint newEndpoint, String reason) {
        CompletableFuture<Void> closed = stop(NodeConnState.RECONNECTING, reason);
        if (newEndpoint != null) {
            this.endpoint = newEndpoint;
        }
        return closed.handle((v, e) -> null).thenRun(this::start);
    }

    private static CompletableFuture<Void> closeQuietly(InboundClient client) {
        if (client == null) {
            return CompletableFuture.completedFuture(null);
        }
        return client.closeGracefully(Duration.ofSeconds(3)).exceptionally(e -> null);
    }

    private void onCmdState(ConnectionState from, ConnectionState to, Throwable cause) {
        String message = cause == null ? null : describe(cause);
        switch (to) {
            case READY -> {
                lastConnectedAt = Instant.now();
                transition(NodeConnState.ONLINE, from == ConnectionState.RECONNECTING || from == ConnectionState.AUTHENTICATING
                        ? "ESL 认证成功" : "ESL 已连接");
            }
            case RECONNECTING -> {
                if (state == NodeConnState.ONLINE) {
                    reconnectCount.incrementAndGet();
                }
                recordError(message);
                transition(NodeConnState.RECONNECTING, message == null ? "连接断开，等待重连" : message);
            }
            case CLOSED -> {
                NodeConnState current = state;
                if (current == NodeConnState.OFFLINE || current == NodeConnState.DISABLED) {
                    return;
                }
                recordError(message);
                if (cause instanceof AuthenticationException || cause instanceof RudeRejectionException) {
                    transition(NodeConnState.AUTH_FAILED, message);
                } else {
                    transition(NodeConnState.OFFLINE, message == null ? "连接已关闭" : message);
                }
            }
            default -> {
                // CONNECTING / AUTHENTICATING / CLOSING 为中间状态，不对外暴露
            }
        }
    }

    private void recordError(String message) {
        if (message != null) {
            lastError = message;
            lastErrorAt = Instant.now();
        }
    }

    /** 状态监听与首次连接失败回调可能并发到达，同步保证同一状态变化只记录一次。 */
    private synchronized void transition(NodeConnState to, String message) {
        NodeConnState from = this.state;
        if (from == to) {
            return;
        }
        this.state = to;
        this.stateSince = Instant.now();
        log.info("节点 {}({}) ESL 状态 {} -> {}: {}", endpoint.name(), nodeId, from, to, message);
        try {
            callbacks.onStateChanged(this, from, to, message);
        } catch (RuntimeException e) {
            log.warn("状态回调异常: {}", e.getMessage());
        }
    }

    static String describe(Throwable cause) {
        Throwable t = unwrap(cause);
        if (t instanceof AuthenticationException) {
            return "ESL 认证失败：密码错误";
        }
        if (t instanceof RudeRejectionException) {
            return "ESL 连接被拒绝（ACL 限制）: " + t.getMessage();
        }
        if (t instanceof java.net.ConnectException) {
            return "TCP 连接失败: " + t.getMessage();
        }
        String msg = t.getMessage();
        return t.getClass().getSimpleName() + (msg == null ? "" : ": " + msg);
    }

    static Throwable unwrap(Throwable t) {
        Throwable cur = t;
        while (cur instanceof CompletionException && cur.getCause() != null) {
            cur = cur.getCause();
        }
        return cur;
    }

    boolean isReady() {
        InboundClient c = cmd;
        return c != null && c.isReady();
    }

    CompletableFuture<ApiResponse> api(String commandLine) {
        InboundClient c = cmd;
        if (c == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("节点连接未建立"));
        }
        return c.api(commandLine);
    }

    CompletableFuture<EslMessage> send(EslCommand command) {
        InboundClient c = cmd;
        if (c == null) {
            return CompletableFuture.failedFuture(new IllegalStateException("节点连接未建立"));
        }
        return c.send(command);
    }

    NodeConnState state() {
        NodeConnState s = state;
        return s == null ? NodeConnState.CONNECTING : s;
    }

    boolean eventOnline() {
        return eventOnline;
    }

    String lastError() {
        return lastError;
    }

    Instant lastErrorAt() {
        return lastErrorAt;
    }

    Instant lastConnectedAt() {
        return lastConnectedAt;
    }

    Instant stateSince() {
        return stateSince;
    }

    int reconnectCount() {
        return reconnectCount.get();
    }
}
