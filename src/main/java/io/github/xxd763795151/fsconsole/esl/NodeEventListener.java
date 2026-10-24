package io.github.xxd763795151.fsconsole.esl;

import io.github.xxd763795151.esl.event.EslEvent;

/**
 * 接收节点事件连接上的系统事件（HEARTBEAT、sofia::gateway_state 等）。在 ESL worker 线程调用，不得阻塞。
 */
public interface NodeEventListener {

    void onNodeEvent(long nodeId, EslEvent event);

    /** 事件队列积压导致丢弃时调用，监听方应将相关缓存标记为可能不完整并重新同步。 */
    default void onEventsDropped(long nodeId) {
    }
}
