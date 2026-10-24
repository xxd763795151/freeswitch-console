package io.github.xxd763795151.fsconsole.log;

import io.github.xxd763795151.fsconsole.security.LoginUser;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.web.socket.TextMessage;
import org.springframework.web.socket.WebSocketSession;

import java.io.IOException;

/**
 * 一个浏览器 WebSocket 连接。发送经过 ConcurrentWebSocketSessionDecorator，慢客户端超出缓冲时丢弃消息而不阻塞。
 */
public final class WsClient {

    private static final Logger log = LoggerFactory.getLogger(WsClient.class);

    private final String id;
    private final WebSocketSession session;
    private final LoginUser user;
    private final String httpSessionId;

    WsClient(String id, WebSocketSession session, LoginUser user, String httpSessionId) {
        this.id = id;
        this.session = session;
        this.user = user;
        this.httpSessionId = httpSessionId;
    }

    public String id() {
        return id;
    }

    public LoginUser user() {
        return user;
    }

    String httpSessionId() {
        return httpSessionId;
    }

    public boolean isOpen() {
        return session.isOpen();
    }

    public void send(String json) {
        if (!session.isOpen()) {
            return;
        }
        try {
            session.sendMessage(new TextMessage(json));
        } catch (IOException | IllegalStateException e) {
            log.debug("WebSocket 发送失败 {}: {}", id, e.getMessage());
        }
    }

    void close() {
        try {
            session.close();
        } catch (IOException ignored) {
            // 忽略
        }
    }
}
