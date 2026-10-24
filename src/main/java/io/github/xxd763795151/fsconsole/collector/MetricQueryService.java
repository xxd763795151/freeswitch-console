package io.github.xxd763795151.fsconsole.collector;

import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * 监控指标查询。指标样本由采集模块写入并归其所有，其他模块通过本接口读取，不直接依赖 Mapper。
 */
@Service
public class MetricQueryService {

    private final MetricSampleMapper mapper;

    public MetricQueryService(MetricSampleMapper mapper) {
        this.mapper = mapper;
    }

    /**
     * 单个节点在一个时间桶内的聚合值，字段为 null 表示该桶内没有对应采样。
     *
     * @param bucketStart 时间桶起点（毫秒）
     * @param onlineRatio 桶内在线采样占比（0~1）
     */
    public record NodeBucket(long nodeId, long bucketStart, Double channels, Integer channelsMax, Double calls,
                             Double sps, Integer spsMax, Integer maxSessions, Double onlineRatio, Integer gatewayDown,
                             Double gatewayUp, Double apiLatencyMs, Integer reconnects) {
    }

    /** 按节点、时间桶聚合 [from, to) 内的样本。 */
    public List<NodeBucket> aggregate(Collection<Long> nodeIds, long from, long to, long bucketMs) {
        if (nodeIds.isEmpty()) {
            return List.of();
        }
        return mapper.aggregate(nodeIds, from, to, bucketMs).stream()
                .map(row -> toBucket(row, bucketMs))
                .toList();
    }

    private static NodeBucket toBucket(Map<String, Object> row, long bucketMs) {
        return new NodeBucket(num(row, "node_id").longValue(), num(row, "bk").longValue() * bucketMs,
                dbl(row, "channels"), integer(row, "channels_max"), dbl(row, "calls"), dbl(row, "sps"),
                integer(row, "sps_max"), integer(row, "max_sessions"), dbl(row, "online_ratio"),
                integer(row, "gateway_down"), dbl(row, "gateway_up"), dbl(row, "api_latency_ms"),
                integer(row, "reconnects"));
    }

    /** H2 返回的列名为大写，MySQL 保持别名原样，两者都兼容。 */
    private static Number num(Map<String, Object> row, String key) {
        Object v = row.get(key);
        if (v == null) {
            v = row.get(key.toUpperCase());
        }
        return v instanceof Number n ? n : null;
    }

    private static Double dbl(Map<String, Object> row, String key) {
        Number n = num(row, key);
        return n == null ? null : n.doubleValue();
    }

    private static Integer integer(Map<String, Object> row, String key) {
        Number n = num(row, key);
        return n == null ? null : n.intValue();
    }
}
