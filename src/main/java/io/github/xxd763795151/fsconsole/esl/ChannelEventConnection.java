package io.github.xxd763795151.fsconsole.esl;

import io.github.xxd763795151.esl.inbound.InboundClient;

import java.time.Duration;
import java.util.concurrent.CompletableFuture;

/**
 * 按需建立的 Channel 事件连接句柄。连接上始终存在按 Unique-ID 的过滤条件，
 * 只接收调用方显式登记的 Channel 的事件，不会收到节点上的全量通话事件。
 * 过滤条件由客户端记录，重连后自动重放。
 */
public final class ChannelEventConnection implements AutoCloseable {

    /** 哨兵过滤：确保连接上至少有一条过滤条件，未登记任何 Channel 时不接收事件。 */
    static final String SENTINEL_UUID = "00000000-0000-0000-0000-000000000000";
    static final String FILTER_HEADER = "Unique-ID";

    private final long nodeId;
    private final InboundClient client;
    private final CompletableFuture<Void> connected;

    ChannelEventConnection(long nodeId, InboundClient client, CompletableFuture<Void> connected) {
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

    /** 首次连接完成（认证、订阅与哨兵过滤均已生效）。 */
    public CompletableFuture<Void> connected() {
        return connected;
    }

    public CompletableFuture<?> addFilter(String uuid) {
        return client.addFilter(FILTER_HEADER, uuid);
    }

    public CompletableFuture<?> removeFilter(String uuid) {
        return client.removeFilter(FILTER_HEADER, uuid);
    }

    @Override
    public void close() {
        client.closeGracefully(Duration.ofSeconds(3)).exceptionally(e -> null);
    }
}
