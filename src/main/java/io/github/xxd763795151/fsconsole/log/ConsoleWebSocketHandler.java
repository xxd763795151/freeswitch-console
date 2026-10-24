package io.github.xxd763795151.fsconsole.log;

import io.github.xxd763795151.esl.command.LogLevel;
import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.esl.NodeStateChangedEvent;
import io.github.xxd763795151.fsconsole.node.service.NodeAccessService;
import io.github.xxd763795151.fsconsole.node.service.NodeDirectory;
import io.github.xxd763795151.fsconsole.security.LoginUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.session.SessionInformation;
import org.springframework.security.core.session.SessionRegistry;
import org.springframework.stereotype.Component;
import org.springframework.web.socket.CloseStatus;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;
import org.springframework.web.socket.handler.ConcurrentWebSocketSessionDecorator;
import org.springframework.web.socket.handler.TextWebSocketHandler;
import org.springframework.web.socket.server.support.HttpSessionHandshakeInterceptor;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 浏览器 WebSocket 入口（/ws）。消息：
 * <pre>
 * → {"type":"subscribe-log","nodeId":1,"level":"INFO"}
 * → {"type":"unsubscribe-log","nodeId":1}
 * ← {"type":"log", ...} / {"type":"log-subscribed", ...} / {"type":"log-stopped", ...}
 * ← {"type":"node-state","nodeId":1,"state":"ONLINE", ...}
 * ← {"type":"error","message":"..."}
 * </pre>
 * 握手经过 Spring Security（需已登录），权限与节点范围在每次订阅时校验。
 */
@Component
public class ConsoleWebSocketHandler extends TextWebSocketHandler {

    private static final Logger log = LoggerFactory.getLogger(ConsoleWebSocketHandler.class);

    private final Map<String, WsClient> clients = new ConcurrentHashMap<>();
    private final LogHub logHub;
    private final NodeAccessService access;
    private final NodeDirectory directory;
    private final SessionRegistry sessionRegistry;
    private final JsonMapper json;

    public ConsoleWebSocketHandler(LogHub logHub, NodeAccessService access, NodeDirectory directory,
                                   SessionRegistry sessionRegistry, JsonMapper json) {
        this.logHub = logHub;
        this.access = access;
        this.directory = directory;
        this.sessionRegistry = sessionRegistry;
        this.json = json;
    }

    @Override
    public void afterConnectionEstablished(WebSocketSession session) throws Exception {
        LoginUser user = session.getPrincipal() instanceof Authentication auth && auth.getPrincipal() instanceof LoginUser u
                ? u : null;
        if (user == null) {
            session.close(CloseStatus.POLICY_VIOLATION.withReason("未登录"));
            return;
        }
        String httpSessionId = (String) session.getAttributes().get(HttpSessionHandshakeInterceptor.HTTP_SESSION_ID_ATTR_NAME);
        WebSocketSession safe = new ConcurrentWebSocketSessionDecorator(session, 5000, 1024 * 1024,
                ConcurrentWebSocketSessionDecorator.OverflowStrategy.DROP);
        clients.put(session.getId(), new WsClient(session.getId(), safe, user, httpSessionId));
    }

    @Override
    protected void handleTextMessage(WebSocketSession session, TextMessage message) {
        WsClient client = clients.get(session.getId());
        if (client == null) {
            return;
        }
        if (!sessionValid(client)) {
            client.send(error("会话已失效，请重新登录"));
            client.close();
            return;
        }
        try {
            JsonNode msg = json.readTree(message.getPayload());
            String type = msg.path("type").asString("");
            switch (type) {
                case "subscribe-log" -> {
                    long nodeId = msg.path("nodeId").asLong(0);
                    LoginUser user = client.user();
                    if (!user.hasPermission("log:view")) {
                        throw BizException.forbidden("缺少权限 log:view");
                    }
                    if (directory.find(nodeId).isEmpty()) {
                        throw BizException.notFound("节点不存在");
                    }
                    if (!access.canAccess(user, nodeId)) {
                        throw BizException.forbidden("无权访问该节点");
                    }
                    LogLevel level = parseLevel(msg.path("level").asString("INFO"));
                    logHub.subscribe(client, nodeId, level);
                }
                case "unsubscribe-log" -> logHub.unsubscribe(client.id(), msg.path("nodeId").asLong(0));
                case "ping" -> client.send("{\"type\":\"pong\"}");
                default -> client.send(error("未知消息类型: " + type));
            }
        } catch (BizException e) {
            client.send(error(e.getMessage()));
        } catch (RuntimeException e) {
            log.debug("WebSocket 消息处理失败: {}", e.getMessage());
            client.send(error("消息格式错误"));
        }
    }

    private static LogLevel parseLevel(String value) {
        try {
            return LogLevel.valueOf(value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw BizException.badRequest("未知日志级别: " + value);
        }
    }

    private boolean sessionValid(WsClient client) {
        if (client.httpSessionId() == null) {
            return false;
        }
        SessionInformation info = sessionRegistry.getSessionInformation(client.httpSessionId());
        return info != null && !info.isExpired();
    }

    @Override
    public void afterConnectionClosed(WebSocketSession session, CloseStatus status) {
        WsClient client = clients.remove(session.getId());
        if (client != null) {
            logHub.unsubscribeAll(client.id());
        }
    }

    @Override
    public void handleTransportError(WebSocketSession session, Throwable exception) {
        log.debug("WebSocket 传输错误: {}", exception.getMessage());
    }

    /** HTTP 会话退出或过期后，关闭对应的 WebSocket 并释放日志订阅。 */
    @Scheduled(fixedDelay = 30_000)
    public void sweep() {
        for (WsClient client : clients.values()) {
            if (!client.isOpen() || !sessionValid(client)) {
                clients.remove(client.id());
                logHub.unsubscribeAll(client.id());
                client.close();
            }
        }
    }

    /** 节点连接状态变化推送给有权查看该节点的用户。 */
    @EventListener
    public void onNodeState(NodeStateChangedEvent event) {
        if (clients.isEmpty()) {
            return;
        }
        Map<String, Object> msg = new LinkedHashMap<>();
        msg.put("type", "node-state");
        msg.put("nodeId", event.nodeId());
        msg.put("nodeName", directory.nameOf(event.nodeId()));
        msg.put("from", event.from());
        msg.put("state", event.to());
        msg.put("message", event.message());
        msg.put("at", event.at());
        String text = json.writeValueAsString(msg);
        for (WsClient client : clients.values()) {
            LoginUser user = client.user();
            if ((user.hasPermission("node:view") || user.hasPermission("dashboard:view"))
                    && access.canAccess(user, event.nodeId())) {
                client.send(text);
            }
        }
    }

    private String error(String message) {
        return json.writeValueAsString(Map.of("type", "error", "message", message));
    }

    public int clientCount() {
        return clients.size();
    }
}
