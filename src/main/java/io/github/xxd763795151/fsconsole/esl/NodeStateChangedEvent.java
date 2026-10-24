package io.github.xxd763795151.fsconsole.esl;

import java.time.Instant;

/**
 * 节点 ESL 连接状态变化（Spring 事件，在 ESL worker 线程同步发布，监听方不得阻塞）。
 */
public record NodeStateChangedEvent(long nodeId, NodeConnState from, NodeConnState to, String message, Instant at) {
}
