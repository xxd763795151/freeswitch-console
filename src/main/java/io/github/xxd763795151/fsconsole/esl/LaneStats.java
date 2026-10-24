package io.github.xxd763795151.fsconsole.esl;

/**
 * 节点命令通道统计。
 *
 * @param recentErrorRate 最近 100 次执行中传输层失败（超时、断线）的比例
 * @param avgLatencyMs    最近响应耗时的指数移动平均
 */
public record LaneStats(long nodeId, int queued, int running, long executed, long failed, long rejected,
                        double recentErrorRate, double avgLatencyMs, long lastLatencyMs) {
}
