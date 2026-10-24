package io.github.xxd763795151.fsconsole.esl;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import io.github.xxd763795151.esl.command.ApiResponse;
import io.github.xxd763795151.esl.command.EslCommand;
import io.github.xxd763795151.esl.exception.CommandTimeoutException;
import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.node.dto.NodeChangedEvent;
import io.github.xxd763795151.fsconsole.node.service.NodeDirectory;
import io.github.xxd763795151.fsconsole.system.setting.Setting;
import io.github.xxd763795151.fsconsole.system.setting.SettingsService;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 统一命令调度中心。所有 FreeSWITCH 命令都经由这里下发，负责：
 * 节点级队列与限流、全局并发限制、交互优先于采集、重查询单独限流、
 * 在途请求合并、结果缓存、超时、结果大小限制与执行统计。
 * 权限校验与审计由调用方（{@link CommandAuthorizer} 及各业务服务）在提交前完成。
 */
@Component
public class EslCommandGateway {

    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(15);

    private final EslTransport transport;
    private final SettingsService settings;
    private final NodeDirectory directory;
    private final Map<Long, Lane> lanes = new ConcurrentHashMap<>();
    private final Map<String, CompletableFuture<CommandResult>> inflight = new ConcurrentHashMap<>();
    private final AtomicInteger globalRunning = new AtomicInteger();
    private final Cache<String, Cached> cache = Caffeine.newBuilder()
            .maximumSize(20_000)
            .expireAfter(new Expiry<String, Cached>() {
                @Override
                public long expireAfterCreate(String key, Cached value, long currentTime) {
                    return value.ttl().toNanos();
                }

                @Override
                public long expireAfterUpdate(String key, Cached value, long currentTime, long currentDuration) {
                    return value.ttl().toNanos();
                }

                @Override
                public long expireAfterRead(String key, Cached value, long currentTime, long currentDuration) {
                    return currentDuration;
                }
            })
            .build();

    public EslCommandGateway(EslTransport transport, SettingsService settings, NodeDirectory directory) {
        this.transport = transport;
        this.settings = settings;
        this.directory = directory;
    }

    /** 执行命令。返回的 future 以 {@link BizException} 表示传输层失败（离线、队列满、超时）。 */
    public CompletableFuture<CommandResult> execute(CommandRequest req) {
        long nodeId = req.nodeId();
        if (!transport.hasSession(nodeId) || !transport.isReady(nodeId)) {
            if (directory.find(nodeId).isEmpty()) {
                return CompletableFuture.failedFuture(BizException.notFound("节点不存在"));
            }
            return CompletableFuture.failedFuture(new BizException(HttpStatus.SERVICE_UNAVAILABLE,
                    "节点 " + directory.nameOf(nodeId) + " 当前" + transport.describeState(nodeId) + "，无法执行命令"));
        }
        String key = req.cacheKey() == null || req.mode() == CommandRequest.Mode.BGAPI ? null : nodeId + "|" + req.cacheKey();
        if (key != null && !req.forceRefresh() && !req.cacheTtl().isZero()) {
            Cached hit = cache.getIfPresent(key);
            if (hit != null) {
                return CompletableFuture.completedFuture(hit.result().asCached());
            }
        }
        CompletableFuture<CommandResult> future = new CompletableFuture<>();
        if (key != null) {
            CompletableFuture<CommandResult> existing = inflight.putIfAbsent(key, future);
            if (existing != null) {
                return existing;
            }
            future.whenComplete((r, e) -> inflight.remove(key, future));
        }
        Lane lane = lanes.computeIfAbsent(nodeId, Lane::new);
        Task task = new Task(req, key, future, System.nanoTime(), timeoutOf(req));
        if (!lane.offer(task, settings.intValue(Setting.DISPATCH_NODE_QUEUE_CAPACITY))) {
            future.completeExceptionally(new BizException(HttpStatus.TOO_MANY_REQUESTS,
                    "节点 " + directory.nameOf(nodeId) + " 命令队列已满，请稍后重试"));
            return future;
        }
        drain(lane);
        return future;
    }

    /** 同步执行，供 Web 请求线程（虚拟线程）使用。 */
    public CommandResult executeSync(CommandRequest req) {
        try {
            return execute(req).join();
        } catch (CompletionException e) {
            if (e.getCause() instanceof RuntimeException re) {
                throw re;
            }
            throw e;
        }
    }

    private Duration timeoutOf(CommandRequest req) {
        if (req.timeout() != null) {
            return req.timeout();
        }
        return directory.find(req.nodeId()).map(n -> Duration.ofMillis(n.commandTimeoutMs())).orElse(DEFAULT_TIMEOUT);
    }

    // ------------------------------------------------------------------ scheduling

    private void drain(Lane lane) {
        List<Task> toStart = new ArrayList<>();
        int nodeLimit = settings.intValue(Setting.DISPATCH_NODE_CONCURRENCY);
        int heavyLimit = settings.intValue(Setting.DISPATCH_NODE_HEAVY_CONCURRENCY);
        int globalLimit = settings.intValue(Setting.DISPATCH_GLOBAL_CONCURRENCY);
        synchronized (lane) {
            while (lane.running < nodeLimit) {
                if (!reserveGlobal(globalLimit)) {
                    break;
                }
                Task task = lane.poll(lane.heavyRunning < heavyLimit);
                if (task == null) {
                    globalRunning.decrementAndGet();
                    break;
                }
                lane.running++;
                if (task.req().heavy()) {
                    lane.heavyRunning++;
                }
                toStart.add(task);
            }
        }
        toStart.forEach(t -> start(lane, t));
    }

    private boolean reserveGlobal(int limit) {
        while (true) {
            int current = globalRunning.get();
            if (current >= limit) {
                return false;
            }
            if (globalRunning.compareAndSet(current, current + 1)) {
                return true;
            }
        }
    }

    private void start(Lane lane, Task task) {
        CommandRequest req = task.req();
        long waitedNanos = System.nanoTime() - task.enqueuedAt();
        long remaining = task.timeout().toNanos() - waitedNanos;
        if (remaining <= 0) {
            finish(lane, task, null, new BizException(HttpStatus.GATEWAY_TIMEOUT,
                    "命令排队等待超时（节点命令积压），未下发到 FreeSWITCH"), 0);
            return;
        }
        if (!transport.isReady(req.nodeId())) {
            finish(lane, task, null, new BizException(HttpStatus.SERVICE_UNAVAILABLE,
                    "节点 " + directory.nameOf(req.nodeId()) + " 已断开，命令未下发"), 0);
            return;
        }
        long startNanos = System.nanoTime();
        CompletableFuture<CommandResult> exec;
        try {
            exec = req.mode() == CommandRequest.Mode.API ? runApi(req, startNanos) : runBgapi(req, startNanos);
        } catch (RuntimeException e) {
            exec = CompletableFuture.failedFuture(e);
        }
        exec.orTimeout(remaining, TimeUnit.NANOSECONDS)
                .whenComplete((result, error) -> finish(lane, task, result, error, System.nanoTime() - startNanos));
    }

    private CompletableFuture<CommandResult> runApi(CommandRequest req, long startNanos) {
        int maxChars = settings.intValue(Setting.DISPATCH_MAX_RESULT_CHARS);
        return transport.api(req.nodeId(), req.command()).thenApply((ApiResponse resp) -> {
            String body = resp.body() == null ? "" : resp.body();
            boolean truncated = body.length() > maxChars;
            if (truncated) {
                body = body.substring(0, maxChars);
            }
            return new CommandResult(req.nodeId(), req.command(), resp.isOk(), body, truncated,
                    (System.nanoTime() - startNanos) / 1_000_000, false, null, Instant.now());
        });
    }

    private CompletableFuture<CommandResult> runBgapi(CommandRequest req, long startNanos) {
        String line = req.command().trim();
        int space = line.indexOf(' ');
        String command = space < 0 ? line : line.substring(0, space);
        String args = space < 0 ? null : line.substring(space + 1).trim();
        String jobUuid = UUID.randomUUID().toString();
        return transport.send(req.nodeId(), new EslCommand.BgApi(command, args == null || args.isEmpty() ? null : args, jobUuid))
                .thenApply(reply -> {
                    String text = reply.replyText() == null ? "" : reply.replyText();
                    return new CommandResult(req.nodeId(), req.command(), text.startsWith("+OK"), text, false,
                            (System.nanoTime() - startNanos) / 1_000_000, false, jobUuid, Instant.now());
                });
    }

    private void finish(Lane lane, Task task, CommandResult result, Throwable error, long elapsedNanos) {
        boolean started;
        synchronized (lane) {
            started = elapsedNanos > 0 || error == null;
            lane.running--;
            if (task.req().heavy()) {
                lane.heavyRunning--;
            }
        }
        globalRunning.decrementAndGet();
        if (error != null) {
            Throwable cause = unwrap(error);
            lane.record(false, elapsedNanos, started);
            task.future().completeExceptionally(translate(task.req(), cause));
        } else {
            lane.record(true, elapsedNanos, true);
            if (task.cacheKey() != null && !task.req().cacheTtl().isZero() && result.ok()) {
                cache.put(task.cacheKey(), new Cached(result, task.req().cacheTtl()));
            }
            task.future().complete(result);
        }
        drain(lane);
        // 全局并发释放后，其他节点上等待的命令也可以继续
        for (Lane other : lanes.values()) {
            if (other != lane && other.hasPending()) {
                drain(other);
            }
        }
    }

    private BizException translate(CommandRequest req, Throwable cause) {
        if (cause instanceof BizException biz) {
            return biz;
        }
        if (cause instanceof TimeoutException || cause instanceof CommandTimeoutException) {
            return new BizException(HttpStatus.GATEWAY_TIMEOUT,
                    "命令执行超时：本地已停止等待，FreeSWITCH 端可能仍在执行");
        }
        return new BizException(HttpStatus.BAD_GATEWAY, "ESL 命令执行失败: " + NodeSession.describe(cause));
    }

    private static Throwable unwrap(Throwable t) {
        return NodeSession.unwrap(t);
    }

    // ------------------------------------------------------------------ cache & lifecycle

    /** 状态变更成功后使相关缓存失效。prefix 为命令前缀，例如 "show channels"。 */
    public void invalidate(long nodeId, String... prefixes) {
        String base = nodeId + "|";
        cache.asMap().keySet().removeIf(k -> {
            if (!k.startsWith(base)) {
                return false;
            }
            if (prefixes.length == 0) {
                return true;
            }
            String cmd = k.substring(base.length());
            for (String p : prefixes) {
                if (cmd.startsWith(p)) {
                    return true;
                }
            }
            return false;
        });
    }

    public LaneStats stats(long nodeId) {
        Lane lane = lanes.get(nodeId);
        return lane == null ? new LaneStats(nodeId, 0, 0, 0, 0, 0, 0, 0, 0) : lane.stats();
    }

    @EventListener
    public void onNodeState(NodeStateChangedEvent event) {
        // 连接状态变化后（重连成功或断开），缓存的运行态数据都不再可信
        invalidate(event.nodeId());
        if (!event.to().isOnline()) {
            Lane lane = lanes.get(event.nodeId());
            if (lane != null) {
                lane.failPending("节点 " + directory.nameOf(event.nodeId()) + " 连接已断开，排队命令已取消（未下发）");
            }
        }
    }

    @EventListener
    public void onNodeChanged(NodeChangedEvent event) {
        if (event.kind() == NodeChangedEvent.Kind.DELETED) {
            Lane lane = lanes.remove(event.nodeId());
            if (lane != null) {
                lane.failPending("节点已删除，排队命令已取消（未下发）");
            }
            invalidate(event.nodeId());
        }
    }

    // ------------------------------------------------------------------ internals

    private record Cached(CommandResult result, Duration ttl) {
    }

    private record Task(CommandRequest req, String cacheKey, CompletableFuture<CommandResult> future,
                        long enqueuedAt, Duration timeout) {
    }

    /** 单节点命令通道。字段由 synchronized(this) 保护。 */
    private static final class Lane {
        private static final int WINDOW = 100;

        private final long nodeId;
        private final ArrayDeque<Task> interactive = new ArrayDeque<>();
        private final ArrayDeque<Task> collect = new ArrayDeque<>();
        int running;
        int heavyRunning;
        private final AtomicLong executed = new AtomicLong();
        private final AtomicLong failed = new AtomicLong();
        private final AtomicLong rejected = new AtomicLong();
        private final boolean[] window = new boolean[WINDOW];
        private int windowPos;
        private int windowSize;
        private volatile double avgLatencyMs;
        private volatile long lastLatencyMs;

        Lane(long nodeId) {
            this.nodeId = nodeId;
        }

        synchronized boolean offer(Task task, int capacity) {
            if (interactive.size() + collect.size() >= capacity) {
                rejected.incrementAndGet();
                return false;
            }
            (task.req().priority() == CommandPriority.INTERACTIVE ? interactive : collect).addLast(task);
            return true;
        }

        synchronized boolean hasPending() {
            return !interactive.isEmpty() || !collect.isEmpty();
        }

        /** 交互请求优先；重查询配额用尽时跳过重查询，取下一个轻量命令。 */
        Task poll(boolean heavyAllowed) {
            Task t = pollFrom(interactive, heavyAllowed);
            return t != null ? t : pollFrom(collect, heavyAllowed);
        }

        private static Task pollFrom(ArrayDeque<Task> queue, boolean heavyAllowed) {
            Iterator<Task> it = queue.iterator();
            while (it.hasNext()) {
                Task t = it.next();
                if (heavyAllowed || !t.req().heavy()) {
                    it.remove();
                    return t;
                }
            }
            return null;
        }

        void failPending(String message) {
            List<Task> pending = new ArrayList<>();
            synchronized (this) {
                pending.addAll(interactive);
                pending.addAll(collect);
                interactive.clear();
                collect.clear();
            }
            pending.forEach(t -> t.future().completeExceptionally(new BizException(HttpStatus.SERVICE_UNAVAILABLE, message)));
        }

        synchronized void record(boolean success, long elapsedNanos, boolean started) {
            if (!started) {
                return;
            }
            executed.incrementAndGet();
            if (!success) {
                failed.incrementAndGet();
            } else {
                long ms = elapsedNanos / 1_000_000;
                lastLatencyMs = ms;
                avgLatencyMs = avgLatencyMs == 0 ? ms : avgLatencyMs * 0.8 + ms * 0.2;
            }
            window[windowPos] = !success;
            windowPos = (windowPos + 1) % WINDOW;
            windowSize = Math.min(windowSize + 1, WINDOW);
        }

        synchronized LaneStats stats() {
            int errors = 0;
            for (int i = 0; i < windowSize; i++) {
                if (window[i]) {
                    errors++;
                }
            }
            double rate = windowSize == 0 ? 0 : (double) errors / windowSize;
            return new LaneStats(nodeId, interactive.size() + collect.size(), running, executed.get(), failed.get(),
                    rejected.get(), rate, Math.round(avgLatencyMs * 10) / 10.0, lastLatencyMs);
        }
    }

    /** 测试辅助：当前全局运行数。 */
    int globalRunning() {
        return globalRunning.get();
    }

    Collection<Long> laneIds() {
        return lanes.keySet();
    }
}
