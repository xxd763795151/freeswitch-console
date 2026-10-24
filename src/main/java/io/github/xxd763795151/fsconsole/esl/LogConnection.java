package io.github.xxd763795151.fsconsole.esl;

import io.github.xxd763795151.esl.command.LogLevel;
import io.github.xxd763795151.esl.inbound.InboundClient;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;

/**
 * 按需建立的日志订阅连接句柄。
 */
public final class LogConnection implements AutoCloseable {

    private final long nodeId;
    private final InboundClient client;

    LogConnection(long nodeId, InboundClient client) {
        this.nodeId = nodeId;
        this.client = client;
    }

    public long nodeId() {
        return nodeId;
    }

    public boolean isReady() {
        return client.isReady();
    }

    public CompletableFuture<?> setLevel(LogLevel level) {
        return client.setLogLevel(level);
    }

    @Override
    public void close() {
        client.closeGracefully(Duration.ofSeconds(3)).exceptionally(e -> null);
    }
}
