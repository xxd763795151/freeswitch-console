package io.github.xxd763795151.fsconsole.collector;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.apache.ibatis.annotations.Param;
import org.apache.ibatis.annotations.Select;

import java.util.Collection;
import java.util.List;
import java.util.Map;

public interface MetricSampleMapper extends BaseMapper<MetricSampleEntity> {

    /**
     * 按节点、时间桶聚合（H2 与 MySQL 通用语法）。
     * 时间桶在子查询中计算，外层按列分组：若在 SELECT 与 GROUP BY 中各写一次带绑定参数的表达式，
     * H2 无法判定两者相同而报 "must be in the GROUP BY list"。
     */
    @Select("""
            <script>
            SELECT t.node_id AS node_id,
                   t.bk AS bk,
                   AVG(t.channels) AS channels,
                   MAX(t.channels_max) AS channels_max,
                   AVG(t.calls) AS calls,
                   AVG(t.sps) AS sps,
                   MAX(t.sps_max) AS sps_max,
                   MAX(t.max_sessions) AS max_sessions,
                   AVG(t.online_flag) AS online_ratio,
                   MAX(t.gateway_down) AS gateway_down,
                   AVG(t.gateway_up) AS gateway_up,
                   AVG(t.api_latency_ms) AS api_latency_ms,
                   SUM(t.reconnects) AS reconnects
            FROM (
                SELECT node_id, FLOOR(sample_time / #{bucket}) AS bk, channels, channels_max, calls, sps, sps_max,
                       max_sessions, CASE WHEN online THEN 1 ELSE 0 END AS online_flag, gateway_down, gateway_up,
                       api_latency_ms, reconnects
                FROM fs_metric_sample
                WHERE sample_time &gt;= #{from} AND sample_time &lt; #{to}
                  AND node_id IN <foreach collection="nodeIds" item="id" open="(" separator="," close=")">#{id}</foreach>
            ) t
            GROUP BY t.node_id, t.bk
            </script>
            """)
    List<Map<String, Object>> aggregate(@Param("nodeIds") Collection<Long> nodeIds, @Param("from") long from,
                                        @Param("to") long to, @Param("bucket") long bucket);
}
