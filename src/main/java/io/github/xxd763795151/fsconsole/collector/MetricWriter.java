package io.github.xxd763795151.fsconsole.collector;

import io.github.xxd763795151.fsconsole.esl.EslCommandGateway;
import io.github.xxd763795151.fsconsole.esl.NodeConnectionManager;
import io.github.xxd763795151.fsconsole.esl.parser.StatusInfo;
import io.github.xxd763795151.fsconsole.node.dto.NodeInfo;
import io.github.xxd763795151.fsconsole.node.service.NodeDirectory;
import io.github.xxd763795151.fsconsole.system.setting.Setting;
import io.github.xxd763795151.fsconsole.system.setting.SettingsService;
import jakarta.annotation.PreDestroy;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;

/**
 * 监控指标聚合与批量写入：
 * 采集结果先在内存按分钟聚合，每分钟生成一条样本放入有界队列（满时丢弃最旧样本），
 * 再由写入任务批量入库。数据库异常时退避暂停写入，不无限重试，也不会导致内存无限增长。
 */
@Component
public class MetricWriter {

    private static final Logger log = LoggerFactory.getLogger(MetricWriter.class);
    private static final int BATCH = 500;

    private final MetricSampleMapper mapper;
    private final NodeDirectory directory;
    private final NodeRuntimeCache runtimeCache;
    private final NodeConnectionManager connections;
    private final EslCommandGateway gateway;
    private final BlockingQueue<MetricSampleEntity> queue;
    private final Map<Long, Window> windows = new ConcurrentHashMap<>();
    private final Map<Long, Integer> lastReconnects = new ConcurrentHashMap<>();
    private final AtomicLong dropped = new AtomicLong();
    private volatile Instant pausedUntil = Instant.EPOCH;
    private volatile int consecutiveFailures;
    private volatile String lastError;

    public MetricWriter(MetricSampleMapper mapper, NodeDirectory directory, NodeRuntimeCache runtimeCache,
                        NodeConnectionManager connections, EslCommandGateway gateway, SettingsService settings) {
        this.mapper = mapper;
        this.directory = directory;
        this.runtimeCache = runtimeCache;
        this.connections = connections;
        this.gateway = gateway;
        this.queue = new ArrayBlockingQueue<>(settings.intValue(Setting.METRIC_QUEUE_CAPACITY));
    }

    /** 记录一次 Channel/Call 计数采样。 */
    void recordCounts(long nodeId, Integer channels, Integer calls) {
        if (channels == null) {
            return;
        }
        Window w = windows.computeIfAbsent(nodeId, k -> new Window());
        synchronized (w) {
            w.channelSum += channels;
            w.channelSamples++;
            w.channelMax = Math.max(w.channelMax, channels);
            if (calls != null) {
                w.calls = calls;
            }
        }
    }

    void recordStatus(long nodeId, StatusInfo status) {
        if (status == null || status.sps() == null) {
            return;
        }
        Window w = windows.computeIfAbsent(nodeId, k -> new Window());
        synchronized (w) {
            w.sps = status.sps();
            w.spsMax = Math.max(w.spsMax, status.sps());
        }
    }

    /** 每分钟（整分后 5 秒）为每个启用节点生成一条样本。 */
    @Scheduled(cron = "5 * * * * *")
    public void flushWindows() {
        long minute = Instant.now().minus(Duration.ofSeconds(5)).toEpochMilli() / 60_000 * 60_000;
        for (NodeInfo node : directory.all()) {
            if (!node.enabled()) {
                continue;
            }
            offer(buildSample(node.id(), minute));
        }
    }

    private MetricSampleEntity buildSample(long nodeId, long minute) {
        RuntimeSnapshot snap = runtimeCache.snapshot(nodeId);
        Window w = windows.remove(nodeId);
        MetricSampleEntity s = new MetricSampleEntity();
        s.setNodeId(nodeId);
        s.setSampleTime(minute);
        boolean online = connections.isOnline(nodeId);
        s.setOnline(online);
        if (w != null && w.channelSamples > 0) {
            s.setChannels((int) Math.round((double) w.channelSum / w.channelSamples));
            s.setChannelsMax(w.channelMax);
            s.setCalls(w.calls);
        } else if (online && snap.channels() != null) {
            s.setChannels(snap.channels());
            s.setChannelsMax(snap.channels());
            s.setCalls(snap.calls());
        }
        if (w != null && w.sps != null) {
            s.setSps(w.sps);
            s.setSpsMax(w.spsMax);
        } else if (online && snap.status() != null) {
            s.setSps(snap.status().sps());
            s.setSpsMax(snap.status().sps());
        }
        if (snap.status() != null) {
            s.setMaxSessions(snap.status().maxSessions());
        }
        if (snap.gatewaysAt() != null) {
            s.setGatewayUp(snap.gatewayTotal() - snap.gatewayAbnormal());
            s.setGatewayDown(snap.gatewayAbnormal());
        }
        double latency = gateway.stats(nodeId).avgLatencyMs();
        s.setApiLatencyMs(latency > 0 ? (int) Math.round(latency) : null);
        int reconnects = connections.info(nodeId).reconnectCount();
        Integer previous = lastReconnects.put(nodeId, reconnects);
        s.setReconnects(previous == null ? 0 : Math.max(0, reconnects - previous));
        return s;
    }

    private void offer(MetricSampleEntity sample) {
        while (!queue.offer(sample)) {
            if (queue.poll() != null) {
                dropped.incrementAndGet();
            }
        }
    }

    @Scheduled(fixedDelay = 10_000, initialDelay = 15_000)
    public void writeBatch() {
        if (Instant.now().isBefore(pausedUntil) || queue.isEmpty()) {
            return;
        }
        List<MetricSampleEntity> batch = new ArrayList<>(BATCH);
        queue.drainTo(batch, BATCH);
        try {
            mapper.insert(batch);
            consecutiveFailures = 0;
            lastError = null;
        } catch (RuntimeException e) {
            consecutiveFailures++;
            lastError = e.getMessage();
            long backoffSec = Math.min(300, 10L << Math.min(consecutiveFailures, 5));
            pausedUntil = Instant.now().plusSeconds(backoffSec);
            log.warn("监控指标写入失败（第 {} 次），暂停写入 {} 秒: {}", consecutiveFailures, backoffSec, e.getMessage());
            // 放回队列，队列满时丢弃最旧的样本
            batch.forEach(this::offer);
        }
    }

    public WriterStats stats() {
        return new WriterStats(queue.size(), queue.remainingCapacity() + queue.size(), dropped.get(),
                consecutiveFailures, lastError, pausedUntil.isAfter(Instant.now()) ? pausedUntil : null);
    }

    void forget(long nodeId) {
        windows.remove(nodeId);
        lastReconnects.remove(nodeId);
    }

    @PreDestroy
    public void flushOnShutdown() {
        if (queue.isEmpty()) {
            return;
        }
        try {
            List<MetricSampleEntity> batch = new ArrayList<>();
            queue.drainTo(batch);
            mapper.insert(batch);
        } catch (RuntimeException e) {
            log.warn("退出时写入监控指标失败: {}", e.getMessage());
        }
    }

    public record WriterStats(int queued, int capacity, long dropped, int consecutiveFailures, String lastError,
                              Instant pausedUntil) {
    }

    private static final class Window {
        long channelSum;
        int channelSamples;
        int channelMax;
        Integer calls;
        Integer sps;
        int spsMax;
    }
}
