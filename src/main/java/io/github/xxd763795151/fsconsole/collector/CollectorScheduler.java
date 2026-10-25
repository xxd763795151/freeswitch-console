package io.github.xxd763795151.fsconsole.collector;

import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.esl.CommandRequest;
import io.github.xxd763795151.fsconsole.esl.CommandResult;
import io.github.xxd763795151.fsconsole.esl.EslCommandGateway;
import io.github.xxd763795151.fsconsole.esl.NodeConnectionManager;
import io.github.xxd763795151.fsconsole.esl.NodeStateChangedEvent;
import io.github.xxd763795151.fsconsole.esl.parser.ModuleParser;
import io.github.xxd763795151.fsconsole.esl.parser.SofiaParser;
import io.github.xxd763795151.fsconsole.esl.parser.StatusInfo;
import io.github.xxd763795151.fsconsole.esl.parser.StatusParser;
import io.github.xxd763795151.fsconsole.node.dto.NodeChangedEvent;
import io.github.xxd763795151.fsconsole.node.dto.NodeInfo;
import io.github.xxd763795151.fsconsole.node.service.NodeDirectory;
import io.github.xxd763795151.fsconsole.system.setting.Setting;
import io.github.xxd763795151.fsconsole.system.setting.SettingsService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Duration;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.stream.Collectors;

/**
 * 后台低频采集。每个（节点，任务）独立调度：
 * <ul>
 *   <li>稳定错峰偏移 + 周期抖动，避免所有节点同时执行；</li>
 *   <li>上次未完成则跳过本次（不重叠）；</li>
 *   <li>失败指数退避（最多 10 倍周期），成功后逐步恢复；</li>
 *   <li>节点离线时暂停，重连成功后立即补采一次。</li>
 * </ul>
 * 所有命令经由调度中心以 COLLECT 优先级执行，结果同时写入命令缓存供页面复用。
 */
@Component
public class CollectorScheduler {

    private static final Logger log = LoggerFactory.getLogger(CollectorScheduler.class);

    public enum Task {
        STATUS(Setting.COLLECT_STATUS_SEC),
        COUNT(Setting.COLLECT_COUNT_SEC),
        SOFIA(Setting.COLLECT_SOFIA_SEC),
        GATEWAY(Setting.COLLECT_GATEWAY_SEC),
        /** 能力探测：仅在连接就绪时执行一次。 */
        CAPABILITY(null);

        final Setting interval;

        Task(Setting interval) {
            this.interval = interval;
        }
    }

    private final EslCommandGateway gateway;
    private final NodeConnectionManager connections;
    private final NodeDirectory directory;
    private final NodeRuntimeCache cache;
    private final MetricWriter metrics;
    private final SettingsService settings;
    private final ScheduledExecutorService timer = Executors.newScheduledThreadPool(2,
            Thread.ofPlatform().name("collector-", 0).daemon(true).factory());
    private final Map<Long, Map<Task, Runner>> runners = new ConcurrentHashMap<>();
    private volatile boolean stopped;

    public CollectorScheduler(EslCommandGateway gateway, NodeConnectionManager connections, NodeDirectory directory,
                              NodeRuntimeCache cache, MetricWriter metrics, SettingsService settings) {
        this.gateway = gateway;
        this.connections = connections;
        this.directory = directory;
        this.cache = cache;
        this.metrics = metrics;
        this.settings = settings;
        cache.onResyncRequest(nodeId -> requestSoon(nodeId, Task.GATEWAY));
    }

    @EventListener(ApplicationReadyEvent.class)
    @Order(20)
    public void startAll() {
        directory.all().stream().filter(NodeInfo::enabled).forEach(n -> ensureNode(n.id()));
    }

    @TransactionalEventListener(fallbackExecution = true)
    public void onNodeChanged(NodeChangedEvent event) {
        NodeInfo node = directory.find(event.nodeId()).orElse(null);
        if (event.kind() == NodeChangedEvent.Kind.DELETED || node == null || !node.enabled()) {
            stopNode(event.nodeId());
        } else {
            ensureNode(event.nodeId());
        }
    }

    @EventListener
    public void onNodeState(NodeStateChangedEvent event) {
        if (event.to().isOnline()) {
            Map<Task, Runner> tasks = runners.get(event.nodeId());
            if (tasks != null) {
                // 重连后先探测能力，再补采基础状态；错开几百毫秒避免集中下发
                long base = 200;
                for (Task t : new Task[]{Task.CAPABILITY, Task.STATUS, Task.COUNT, Task.SOFIA, Task.GATEWAY}) {
                    Runner r = tasks.get(t);
                    if (r != null) {
                        r.scheduleIn(base + ThreadLocalRandom.current().nextLong(300));
                        base += 300;
                    }
                }
            }
        }
    }

    private void ensureNode(long nodeId) {
        runners.computeIfAbsent(nodeId, id -> {
            Map<Task, Runner> map = new EnumMap<>(Task.class);
            for (Task t : Task.values()) {
                Runner r = new Runner(id, t);
                map.put(t, r);
                if (t != Task.CAPABILITY) {
                    r.scheduleIn(stableOffset(id, t));
                }
            }
            return map;
        });
    }

    private void stopNode(long nodeId) {
        Map<Task, Runner> map = runners.remove(nodeId);
        if (map != null) {
            map.values().forEach(Runner::cancel);
        }
        metrics.forget(nodeId);
    }

    /** 事件触发的补采（例如网关状态变化），合并为几秒后执行一次。 */
    void requestSoon(long nodeId, Task task) {
        Map<Task, Runner> map = runners.get(nodeId);
        if (map != null && map.get(task) != null) {
            map.get(task).scheduleSoon(3000);
        }
    }

    /**
     * 状态变更后请求补采（合并为几秒后执行一次；正在执行时完成后再补一次）。
     * 例如 Profile / 网关操作后补采 SOFIA、GATEWAY，模块加载卸载后重新探测 CAPABILITY。
     */
    public void requestResync(long nodeId, Task... tasks) {
        for (Task t : tasks) {
            requestSoon(nodeId, t);
        }
    }

    /**
     * 立即执行指定采集（不与同一任务的在途执行重叠，正在执行时复用其结果）。
     * 节点离线或未启用时以 503 失败。
     */
    public CompletableFuture<Void> refreshNow(long nodeId, Task... tasks) {
        Map<Task, Runner> map = runners.get(nodeId);
        if (map == null || !connections.isOnline(nodeId)) {
            return CompletableFuture.failedFuture(new BizException(HttpStatus.SERVICE_UNAVAILABLE,
                    "节点 " + directory.nameOf(nodeId) + " 当前不在线，无法刷新"));
        }
        List<CompletableFuture<Void>> futures = new ArrayList<>();
        for (Task t : tasks) {
            Runner r = map.get(t);
            if (r != null) {
                futures.add(r.runNow());
            }
        }
        return CompletableFuture.allOf(futures.toArray(CompletableFuture[]::new));
    }

    private long periodMillis(Task task) {
        return settings.intValue(task.interval) * 1000L;
    }

    /** 稳定错峰偏移：同一节点同一任务每次启动的相位一致，不同节点均匀分散。 */
    long stableOffset(long nodeId, Task task) {
        long period = periodMillis(task);
        return Math.floorMod(Objects.hash(nodeId, task.name()) * 2654435761L, period);
    }

    // ------------------------------------------------------------------ collection

    private CompletableFuture<Void> collect(long nodeId, Task task) {
        return switch (task) {
            case STATUS -> run(nodeId, "status", settings.seconds(Setting.CACHE_STATUS_SEC), false)
                    .thenAccept(r -> {
                        StatusInfo info = StatusParser.parse(r.body());
                        cache.updateStatus(nodeId, info);
                        metrics.recordStatus(nodeId, info);
                    });
            case COUNT -> run(nodeId, "show channels count", settings.seconds(Setting.CACHE_COUNT_SEC), false)
                    .thenCombine(run(nodeId, "show calls count", settings.seconds(Setting.CACHE_COUNT_SEC), false),
                            (ch, ca) -> {
                                Integer channels = StatusParser.parseCount(ch.body());
                                Integer calls = StatusParser.parseCount(ca.body());
                                cache.updateCounts(nodeId, channels, calls);
                                metrics.recordCounts(nodeId, channels, calls);
                                return null;
                            });
            case SOFIA -> {
                if (Boolean.FALSE.equals(cache.sofiaAvailable(nodeId))) {
                    yield CompletableFuture.completedFuture(null);
                }
                yield run(nodeId, "sofia xmlstatus", settings.seconds(Setting.CACHE_SOFIA_SEC), true)
                        .thenAccept(r -> {
                            if (!r.ok()) {
                                cache.markSofiaUnavailable(nodeId);
                                return;
                            }
                            cache.updateProfiles(nodeId, SofiaParser.profiles(r.body()));
                        });
            }
            case GATEWAY -> {
                if (Boolean.FALSE.equals(cache.sofiaAvailable(nodeId))) {
                    yield CompletableFuture.completedFuture(null);
                }
                yield run(nodeId, "sofia xmlstatus gateway", settings.seconds(Setting.CACHE_GATEWAY_SEC), true)
                        .thenAccept(r -> {
                            if (r.ok()) {
                                cache.updateGateways(nodeId, SofiaParser.gateways(r.body()));
                            }
                        });
            }
            case CAPABILITY -> run(nodeId, "version", Duration.ofHours(1), false)
                    .thenCombine(run(nodeId, "show modules as json", settings.seconds(Setting.CACHE_MODULE_SEC), true),
                            (v, m) -> {
                                String version = v.ok() ? v.text() : null;
                                if (!m.ok() || m.truncated()) {
                                    // 模块列表不可用或不完整时不更新能力数据（能力保持“未知”），记录为采集失败
                                    cache.updateCapabilities(nodeId, version, null, null);
                                    throw new IllegalStateException(m.truncated() ? "模块列表结果被截断，能力未知"
                                            : "查询模块列表失败: " + m.text());
                                }
                                Set<String> modules = ModuleParser.parse(m.body()).stream()
                                        .map(ModuleParser.ModuleInfo::name).collect(Collectors.toSet());
                                cache.updateCapabilities(nodeId, version, modules, ModuleParser.apiNames(m.body()));
                                return null;
                            });
        };
    }

    /** 采集请求：后台优先级，跳过缓存读取但写入缓存。 */
    private CompletableFuture<CommandResult> run(long nodeId, String command, Duration ttl, boolean heavy) {
        CommandRequest.Builder b = CommandRequest.api(nodeId, command).collect().cache(ttl).refresh(true);
        if (heavy) {
            b.heavy();
        }
        return gateway.execute(b.build());
    }

    @PreDestroy
    public void shutdown() {
        stopped = true;
        timer.shutdownNow();
    }

    /** 单个（节点，任务）的调度器。 */
    private final class Runner {
        private final long nodeId;
        private final Task task;
        private final AtomicBoolean running = new AtomicBoolean();
        private volatile ScheduledFuture<?> next;
        private volatile boolean cancelled;
        private volatile int failures;
        /** 执行期间收到补采请求：本次完成后尽快再执行一次。 */
        private volatile boolean rerun;
        /** 当前在途执行（供 runNow 复用）。 */
        private volatile CompletableFuture<Void> current;

        Runner(long nodeId, Task task) {
            this.nodeId = nodeId;
            this.task = task;
        }

        synchronized void scheduleIn(long delayMs) {
            if (cancelled || stopped) {
                return;
            }
            ScheduledFuture<?> prev = next;
            if (prev != null) {
                prev.cancel(false);
            }
            next = timer.schedule(this::fire, Math.max(0, delayMs), TimeUnit.MILLISECONDS);
        }

        /**
         * 若下次执行在 delayMs 之后（或尚未安排、已执行过），则提前到 delayMs（用于事件触发的合并补采）；
         * 正在执行时只做标记，完成后再补一次，保证同一任务不重叠。
         */
        synchronized void scheduleSoon(long delayMs) {
            if (running.get()) {
                rerun = true;
                return;
            }
            ScheduledFuture<?> prev = next;
            if (prev == null || prev.isDone() || prev.getDelay(TimeUnit.MILLISECONDS) > delayMs) {
                scheduleIn(delayMs);
            }
        }

        /** 立即执行；正在执行时返回在途执行。 */
        CompletableFuture<Void> runNow() {
            CompletableFuture<Void> inflight = current;
            if (running.get() && inflight != null) {
                return inflight;
            }
            CompletableFuture<Void> f = fire();
            if (f == null) {
                inflight = current;
                return running.get() && inflight != null ? inflight : CompletableFuture.completedFuture(null);
            }
            return f;
        }

        void cancel() {
            cancelled = true;
            ScheduledFuture<?> prev = next;
            if (prev != null) {
                prev.cancel(false);
            }
        }

        /** @return 本次执行的 future；未执行（已取消、离线或上次未完成）时返回 null */
        private CompletableFuture<Void> fire() {
            if (cancelled || stopped) {
                return null;
            }
            if (!connections.isOnline(nodeId)) {
                // 离线时暂停采集，等待重连事件触发；周期性检查以防漏掉事件
                if (task != Task.CAPABILITY) {
                    scheduleIn(periodMillis(task));
                }
                return null;
            }
            if (!running.compareAndSet(false, true)) {
                // 上次采集未完成，跳过本次（完成后会重新调度）
                return null;
            }
            long start = System.nanoTime();
            CompletableFuture<Void> f;
            try {
                f = collect(nodeId, task);
            } catch (RuntimeException e) {
                f = CompletableFuture.failedFuture(e);
            }
            CompletableFuture<Void> done = f.whenComplete((v, e) -> {
                running.set(false);
                long elapsedMs = (System.nanoTime() - start) / 1_000_000;
                if (e == null) {
                    failures = failures / 2;
                    cache.recordCollect(nodeId, task.name(), true, null, elapsedMs);
                } else {
                    failures++;
                    String msg = e.getCause() != null ? e.getCause().getMessage() : e.getMessage();
                    cache.recordCollect(nodeId, task.name(), false, msg, elapsedMs);
                    log.debug("节点 {} 采集 {} 失败({}次): {}", nodeId, task, failures, msg);
                }
                if (rerun) {
                    rerun = false;
                    scheduleIn(1000);
                } else if (task != Task.CAPABILITY) {
                    scheduleIn(nextDelay(elapsedMs));
                }
            });
            current = done;
            return done;
        }

        private long nextDelay(long elapsedMs) {
            long period = periodMillis(task);
            long base = failures == 0 ? period : Math.min(period * (1L << Math.min(failures, 4)), period * 10);
            long jitter = (long) (base * 0.1);
            long delay = base - elapsedMs + ThreadLocalRandom.current().nextLong(-jitter, jitter + 1);
            return Math.max(1000, delay);
        }
    }
}
