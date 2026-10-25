package io.github.xxd763795151.fsconsole.collector;

import com.fasterxml.jackson.annotation.JsonProperty;
import io.github.xxd763795151.fsconsole.esl.LaneStats;
import io.github.xxd763795151.fsconsole.esl.NodeConnectionInfo;
import io.github.xxd763795151.fsconsole.esl.parser.SofiaParser.ProfileSummary;
import io.github.xxd763795151.fsconsole.esl.parser.StatusInfo;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 节点运行态只读快照。
 */
public record RuntimeSnapshot(long nodeId, NodeConnectionInfo connection, String version, StatusInfo status,
                              Instant statusAt, Integer channels, Integer calls, Instant countsAt,
                              List<ProfileSummary> profiles, Instant profilesAt, int gatewayTotal, int gatewayAbnormal,
                              Instant gatewaysAt, Boolean sofiaAvailable, List<String> modules, boolean dataIncomplete,
                              LaneStats lane, Map<String, CollectView> collect) {

    /** 派生字段：record 的非组件方法默认不序列化，显式输出供前端判断节点是否在线。 */
    @JsonProperty("online")
    public boolean online() {
        return connection != null && connection.state().isOnline();
    }

    public record CollectView(int consecutiveFailures, String lastError, Instant lastErrorAt, Instant lastSuccessAt,
                              long lastDurationMs) {
    }
}
