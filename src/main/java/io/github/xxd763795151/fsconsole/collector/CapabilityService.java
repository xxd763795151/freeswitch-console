package io.github.xxd763795151.fsconsole.collector;

import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.node.dto.NodeChangedEvent;
import io.github.xxd763795151.fsconsole.node.dto.NodeInfo;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 节点能力探测结果（支持 / 不支持 / 未知 三态）。数据来自连接就绪后的低频只读探测
 * （version、show modules as json），重连或平台执行模块加载 / 卸载后重新探测；
 * 未探测、探测失败或结果被截断时为“未知”，调用方应据此提示限制而不是假定可用。
 */
@Service
public class CapabilityService {

    private static final Duration MANUAL_REFRESH_INTERVAL = Duration.ofMinutes(1);

    private final NodeRuntimeCache cache;
    private final CollectorScheduler collector;
    private final Map<Long, Instant> lastManualRefresh = new ConcurrentHashMap<>();

    public CapabilityService(NodeRuntimeCache cache, CollectorScheduler collector) {
        this.cache = cache;
        this.collector = collector;
    }

    public record Item(String key, String label, Capability.Status status, List<String> requires, String detail) {
    }

    /**
     * @param probeError 最近一次能力探测失败原因（成功后为 null）
     */
    public record CapabilityView(long nodeId, String nodeName, boolean online, String version, Instant probedAt,
                                 String probeError, int apiCount, List<String> modules, List<Item> items) {
    }

    public CapabilityView view(NodeInfo node) {
        RuntimeSnapshot snap = cache.snapshot(node.id());
        Set<String> apis = cache.apiNames(node.id());
        Set<String> modules = snap.modules() == null ? null : Set.copyOf(snap.modules());
        List<Item> items = new ArrayList<>();
        for (Capability c : Capability.values()) {
            items.add(item(c, apis, modules));
        }
        RuntimeSnapshot.CollectView probe = snap.collect().get(CollectorScheduler.Task.CAPABILITY.name());
        String error = probe != null && probe.consecutiveFailures() > 0 ? probe.lastError() : null;
        return new CapabilityView(node.id(), node.name(), snap.online(), snap.version(), cache.capabilitiesAt(node.id()),
                error, apis == null ? 0 : apis.size(), snap.modules(), items);
    }

    public Capability.Status status(long nodeId, Capability capability) {
        RuntimeSnapshot snap = cache.snapshot(nodeId);
        Set<String> modules = snap.modules() == null ? null : Set.copyOf(snap.modules());
        return item(capability, cache.apiNames(nodeId), modules).status();
    }

    /** 功能不受支持时拒绝执行；未知时放行（由实际执行结果判断），由调用方在界面提示。 */
    public void requireNotUnsupported(NodeInfo node, Capability capability) {
        if (status(node.id(), capability) == Capability.Status.UNSUPPORTED) {
            throw new BizException(HttpStatus.UNPROCESSABLE_ENTITY,
                    "节点 " + node.name() + " 不支持「" + capability.label() + "」（缺少所需模块或 API）");
        }
    }

    /** 手动重新探测（每节点每分钟最多一次，复用采集任务，不与在途探测重叠）。 */
    public CapabilityView refresh(NodeInfo node) {
        Instant now = Instant.now();
        Instant last = lastManualRefresh.get(node.id());
        if (last != null && last.plus(MANUAL_REFRESH_INTERVAL).isAfter(now)) {
            throw new BizException(HttpStatus.TOO_MANY_REQUESTS, "能力探测每分钟最多手动执行一次，请稍后再试");
        }
        lastManualRefresh.put(node.id(), now);
        try {
            collector.refreshNow(node.id(), CollectorScheduler.Task.CAPABILITY).get(30, TimeUnit.SECONDS);
        } catch (TimeoutException e) {
            throw new BizException(HttpStatus.GATEWAY_TIMEOUT, "能力探测等待超时，结果稍后在页面刷新后可见");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new BizException(HttpStatus.SERVICE_UNAVAILABLE, "能力探测被中断");
        } catch (Exception e) {
            Throwable cause = e instanceof java.util.concurrent.ExecutionException || e instanceof CompletionException
                    ? e.getCause() : e;
            if (cause instanceof BizException biz) {
                throw biz;
            }
            // 探测失败也返回当前视图，失败原因体现在 probeError 中
        }
        return view(node);
    }

    @EventListener
    public void onNodeChanged(NodeChangedEvent event) {
        if (event.kind() == NodeChangedEvent.Kind.DELETED) {
            lastManualRefresh.remove(event.nodeId());
        }
    }

    static Item item(Capability c, Set<String> apis, Set<String> modules) {
        List<String> requires = new ArrayList<>();
        c.modules().forEach(m -> requires.add("模块 " + m));
        c.apis().forEach(a -> requires.add("API " + a));
        if (apis == null || modules == null) {
            return new Item(c.name(), c.label(), Capability.Status.UNKNOWN, requires, "尚未完成能力探测（节点离线、探测失败或结果不完整）");
        }
        List<String> missing = new ArrayList<>();
        c.modules().stream().filter(m -> !modules.contains(m)).forEach(m -> missing.add("模块 " + m));
        c.apis().stream().filter(a -> !apis.contains(a)).forEach(a -> missing.add("API " + a));
        if (missing.isEmpty()) {
            return new Item(c.name(), c.label(), Capability.Status.SUPPORTED, requires, null);
        }
        return new Item(c.name(), c.label(), Capability.Status.UNSUPPORTED, requires, "缺少 " + String.join("、", missing));
    }
}
