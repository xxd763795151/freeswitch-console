package io.github.xxd763795151.fsconsole.esl;

import java.time.Instant;

/**
 * 节点 ESL 连接状态快照。
 */
public record NodeConnectionInfo(long nodeId, NodeConnState state, boolean eventOnline, String lastError,
                                 Instant lastErrorAt, Instant lastConnectedAt, Instant stateSince,
                                 int reconnectCount) {

    public static NodeConnectionInfo disabled(long nodeId) {
        return new NodeConnectionInfo(nodeId, NodeConnState.DISABLED, false, null, null, null, null, 0);
    }
}
