package io.github.xxd763795151.fsconsole.esl;

import io.github.xxd763795151.esl.inbound.InboundClient;

import java.time.Duration;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

/**
 * 按需建立的通话追踪事件连接句柄。连接上始终保留哨兵过滤，只接收调用方显式登记的过滤条件匹配的事件；
 * 允许的过滤头有限（不允许按事件名等宽泛条件放开全量事件）。过滤条件由客户端记录，重连后自动重放。
 */
public final class TraceEventConnection implements AutoCloseable {

    /** 允许登记的过滤头。 */
    public static final Set<String> FILTER_HEADERS = Set.of("Unique-ID", "Channel-Call-UUID",
            "Caller-Caller-ID-Number", "Caller-Destination-Number");

    private final long nodeId;
    private final InboundClient client;
    private final CompletableFuture<Void> connected;

    TraceEventConnection(long nodeId, InboundClient client, CompletableFuture<Void> connected) {
        this.nodeId = nodeId;
        this.client = client;
        this.connected = connected;
    }

    public long nodeId() {
        return nodeId;
    }

    public boolean isReady() {
        return client.isReady();
    }

    public CompletableFuture<Void> connected() {
        return connected;
    }

    public CompletableFuture<?> addFilter(String header, String value) {
        check(header, value);
        return client.addFilter(header, value);
    }

    public CompletableFuture<?> removeFilter(String header, String value) {
        check(header, value);
        return client.removeFilter(header, value);
    }

    private static void check(String header, String value) {
        if (!FILTER_HEADERS.contains(header)) {
            throw new IllegalArgumentException("不允许的过滤头: " + header);
        }
        if (value == null || value.isBlank() || value.chars().anyMatch(c -> c <= ' ' || c == 127)) {
            throw new IllegalArgumentException("过滤值不能为空或包含空白 / 控制字符");
        }
    }

    @Override
    public void close() {
        client.closeGracefully(Duration.ofSeconds(3)).exceptionally(e -> null);
    }
}
