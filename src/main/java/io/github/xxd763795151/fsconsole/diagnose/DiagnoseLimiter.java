package io.github.xxd763795151.fsconsole.diagnose;

import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.node.dto.NodeChangedEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;

/**
 * 单节点诊断并发限制：同一节点同一时间只执行一个诊断（健康检查 / 通话诊断 / 网关诊断），其余立即拒绝而不排队。
 */
@Component
public class DiagnoseLimiter {

    private final Map<Long, Semaphore> permits = new ConcurrentHashMap<>();

    /** 获取诊断许可，使用 try-with-resources 释放。 */
    public Permit acquire(long nodeId, String nodeName) {
        Semaphore s = permits.computeIfAbsent(nodeId, id -> new Semaphore(1));
        if (!s.tryAcquire()) {
            throw new BizException(HttpStatus.TOO_MANY_REQUESTS, "节点 " + nodeName + " 正在执行其他诊断，请稍后再试");
        }
        return s::release;
    }

    @EventListener
    public void onNodeChanged(NodeChangedEvent event) {
        if (event.kind() == NodeChangedEvent.Kind.DELETED) {
            permits.remove(event.nodeId());
        }
    }

    @FunctionalInterface
    public interface Permit extends AutoCloseable {
        @Override
        void close();
    }
}
