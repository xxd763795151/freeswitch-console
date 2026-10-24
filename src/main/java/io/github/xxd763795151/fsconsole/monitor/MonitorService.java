package io.github.xxd763795151.fsconsole.monitor;

import io.github.xxd763795151.fsconsole.collector.MetricQueryService.NodeBucket;
import io.github.xxd763795151.fsconsole.collector.MetricQueryService;
import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.node.dto.NodeInfo;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.TreeMap;

/**
 * 监控趋势：在数据库中按节点 + 时间桶聚合，再在内存中跨节点汇总。
 */
@Service
public class MonitorService {

    private final MetricQueryService metricQuery;

    public MonitorService(MetricQueryService metricQuery) {
        this.metricQuery = metricQuery;
    }

    public enum Range {
        H1(Duration.ofHours(1), Duration.ofMinutes(1)),
        H24(Duration.ofHours(24), Duration.ofMinutes(5)),
        D7(Duration.ofDays(7), Duration.ofMinutes(30));

        final Duration span;
        final Duration bucket;

        Range(Duration span, Duration bucket) {
            this.span = span;
            this.bucket = bucket;
        }

        public static Range parse(String value) {
            return switch (value == null ? "1h" : value) {
                case "1h" -> H1;
                case "24h" -> H24;
                case "7d" -> D7;
                default -> throw BizException.badRequest("range 仅支持 1h / 24h / 7d");
            };
        }
    }

    public Trend trend(List<NodeInfo> nodes, Range range) {
        long bucket = range.bucket.toMillis();
        long to = System.currentTimeMillis();
        long from = (to - range.span.toMillis()) / bucket * bucket;
        List<Long> ids = nodes.stream().map(NodeInfo::id).toList();
        TreeMap<Long, Acc> buckets = new TreeMap<>();
        for (long t = from; t < to; t += bucket) {
            buckets.put(t, new Acc());
        }
        for (NodeBucket b : metricQuery.aggregate(ids, from, to, bucket)) {
            buckets.computeIfAbsent(b.bucketStart(), k -> new Acc()).add(b);
        }
        List<Point> points = new ArrayList<>(buckets.size());
        buckets.forEach((t, acc) -> points.add(acc.toPoint(t)));
        return new Trend(range.name(), bucket, ids.size(), points);
    }

    private static final class Acc {
        int nodes;
        Double channels;
        Integer channelsMax;
        Double calls;
        Double sps;
        Integer spsMax;
        Integer maxSessions;
        double onlineNodes;
        Integer gatewayDown;
        Double gatewayUp;
        double latencySum;
        int latencyCount;
        int reconnects;

        void add(NodeBucket b) {
            nodes++;
            channels = sum(channels, b.channels());
            channelsMax = sum(channelsMax, b.channelsMax());
            calls = sum(calls, b.calls());
            sps = sum(sps, b.sps());
            spsMax = sum(spsMax, b.spsMax());
            maxSessions = sum(maxSessions, b.maxSessions());
            onlineNodes += b.onlineRatio() == null ? 0 : b.onlineRatio();
            gatewayDown = sum(gatewayDown, b.gatewayDown());
            gatewayUp = sum(gatewayUp, b.gatewayUp());
            if (b.apiLatencyMs() != null) {
                latencySum += b.apiLatencyMs();
                latencyCount++;
            }
            reconnects += b.reconnects() == null ? 0 : b.reconnects();
        }

        private static Double sum(Double a, Double b) {
            if (b == null) {
                return a;
            }
            return (a == null ? 0 : a) + b;
        }

        private static Integer sum(Integer a, Integer b) {
            if (b == null) {
                return a;
            }
            return (a == null ? 0 : a) + b;
        }

        Point toPoint(long t) {
            return new Point(t, nodes == 0 ? null : round(channels), channelsMax, nodes == 0 ? null : round(calls),
                    nodes == 0 ? null : round(sps), spsMax, maxSessions,
                    nodes == 0 ? null : Math.round(onlineNodes * 10) / 10.0, gatewayDown,
                    gatewayUp == null ? null : (int) Math.round(gatewayUp),
                    latencyCount == 0 ? null : Math.round(latencySum / latencyCount * 10) / 10.0,
                    nodes == 0 ? null : reconnects);
        }

        private static Double round(Double v) {
            return v == null ? null : Math.round(v * 10) / 10.0;
        }
    }

    /**
     * @param channels    Channel 数（各节点桶内平均值之和）
     * @param channelsMax 各节点桶内峰值之和
     * @param onlineNodes 在线节点数（桶内平均）
     */
    public record Point(long time, Double channels, Integer channelsMax, Double calls, Double sps, Integer spsMax,
                        Integer maxSessions, Double onlineNodes, Integer gatewayDown, Integer gatewayUp,
                        Double apiLatencyMs, Integer reconnects) {
    }

    public record Trend(String range, long bucketMs, int nodeCount, List<Point> points) {
    }
}
