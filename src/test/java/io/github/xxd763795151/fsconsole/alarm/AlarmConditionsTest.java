package io.github.xxd763795151.fsconsole.alarm;

import io.github.xxd763795151.fsconsole.collector.RuntimeSnapshot;
import io.github.xxd763795151.fsconsole.esl.LaneStats;
import io.github.xxd763795151.fsconsole.esl.NodeConnState;
import io.github.xxd763795151.fsconsole.esl.NodeConnectionInfo;
import io.github.xxd763795151.fsconsole.esl.parser.SofiaParser.ProfileSummary;
import io.github.xxd763795151.fsconsole.esl.parser.StatusInfo;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class AlarmConditionsTest {

    private static final Instant NOW = Instant.parse("2026-10-26T00:00:00Z");
    private static final AlarmConditions.Threshold NONE = new AlarmConditions.Threshold(AlarmType.ThresholdMode.NONE, null, null, Set.of());

    private static RuntimeSnapshot snapshot(NodeConnState state, Integer channels, Instant countsAt, List<ProfileSummary> profiles,
                                            Instant profilesAt, Instant gatewaysAt, Map<String, RuntimeSnapshot.CollectView> collect,
                                            LaneStats lane) {
        NodeConnectionInfo conn = new NodeConnectionInfo(1, state, true, "auth rejected", null, null, NOW, 0);
        StatusInfo status = new StatusInfo(100L, "1.10", true, 10L, channels, 0, 0, 3, 30, 5, 2, 100, 97.0);
        return new RuntimeSnapshot(1, conn, "1.10", status, NOW, channels, 1, countsAt, profiles, profilesAt, 0, 0, gatewaysAt,
                true, List.of(), false, lane, collect);
    }

    private static AlarmConditions.Input input(RuntimeSnapshot snap, List<Map<String, String>> gateways, Set<String> known) {
        Duration age = Duration.ofMinutes(3);
        return new AlarmConditions.Input("n1", snap, gateways, known, age, age, age, age, NOW);
    }

    private static RuntimeSnapshot online() {
        return snapshot(NodeConnState.ONLINE, 85, NOW, List.of(), NOW, NOW, Map.of(), null);
    }

    @Test
    void nodeOfflineAndAuthFailedAreSeparate() {
        RuntimeSnapshot reconnecting = snapshot(NodeConnState.RECONNECTING, null, null, List.of(), null, null, Map.of(), null);
        assertThat(AlarmConditions.evaluate(AlarmType.NODE_OFFLINE, NONE, input(reconnecting, List.of(), Set.of()))
                .observations().getFirst().triggered()).isTrue();
        RuntimeSnapshot auth = snapshot(NodeConnState.AUTH_FAILED, null, null, List.of(), null, null, Map.of(), null);
        assertThat(AlarmConditions.evaluate(AlarmType.NODE_OFFLINE, NONE, input(auth, List.of(), Set.of()))
                .observations().getFirst().triggered()).isFalse();
        AlarmConditions.Observation o = AlarmConditions.evaluate(AlarmType.AUTH_FAILED, NONE, input(auth, List.of(), Set.of()))
                .observations().getFirst();
        assertThat(o.triggered()).isTrue();
        assertThat(o.message()).contains("auth rejected");
        // 采集类条件在节点离线时视为数据缺失，不改变告警状态
        assertThat(AlarmConditions.evaluate(AlarmType.GATEWAY_ABNORMAL, NONE, input(reconnecting, List.of(), Set.of())).missing()).isTrue();
    }

    @Test
    void staleOrMissingDataDoesNotProduceObservations() {
        RuntimeSnapshot stale = snapshot(NodeConnState.ONLINE, 85, NOW.minus(Duration.ofMinutes(10)), List.of(),
                NOW.minus(Duration.ofMinutes(10)), null, Map.of(), null);
        AlarmConditions.Threshold pct = new AlarmConditions.Threshold(AlarmType.ThresholdMode.PERCENT, 80.0, 70.0, Set.of());
        assertThat(AlarmConditions.evaluate(AlarmType.CHANNEL_THRESHOLD, pct, input(stale, List.of(), Set.of())).missing()).isTrue();
        assertThat(AlarmConditions.evaluate(AlarmType.PROFILE_ABNORMAL, NONE, input(stale, List.of(), Set.of())).missing()).isTrue();
        assertThat(AlarmConditions.evaluate(AlarmType.GATEWAY_ABNORMAL, NONE, input(stale, List.of(), Set.of())).missing()).isTrue();
        assertThat(AlarmConditions.evaluate(AlarmType.STATUS_QUERY_FAILED,
                new AlarmConditions.Threshold(AlarmType.ThresholdMode.ABSOLUTE, 3.0, 1.0, Set.of()), input(stale, List.of(), Set.of())).missing()).isTrue();
        LaneStats few = new LaneStats(1, 0, 0, 5, 1, 0, 0.5, 10, 10);
        RuntimeSnapshot lane = snapshot(NodeConnState.ONLINE, 1, NOW, List.of(), NOW, NOW, Map.of(), few);
        assertThat(AlarmConditions.evaluate(AlarmType.API_TIMEOUT, pct, input(lane, List.of(), Set.of())).missing()).isTrue();
    }

    @Test
    void numericThresholdsUseRecoveryValue() {
        AlarmConditions.Threshold pct = new AlarmConditions.Threshold(AlarmType.ThresholdMode.PERCENT, 80.0, 70.0, Set.of());
        AlarmConditions.Observation o = AlarmConditions.evaluate(AlarmType.CHANNEL_THRESHOLD, pct, input(online(), List.of(), Set.of()))
                .observations().getFirst();
        assertThat(o.value()).isEqualTo(85.0);
        assertThat(o.display()).isEqualTo("85%");
        assertThat(o.triggered()).isTrue();
        assertThat(o.recovered()).isFalse();
        AlarmConditions.Threshold abs = new AlarmConditions.Threshold(AlarmType.ThresholdMode.ABSOLUTE, 90.0, 80.0, Set.of());
        AlarmConditions.Observation between = AlarmConditions.evaluate(AlarmType.CHANNEL_THRESHOLD, abs,
                input(online(), List.of(), Set.of())).observations().getFirst();
        assertThat(between.triggered()).isFalse();
        assertThat(between.recovered()).isFalse();

        Map<String, RuntimeSnapshot.CollectView> collect = Map.of(
                "STATUS", new RuntimeSnapshot.CollectView(4, "timeout", NOW, null, 0),
                "SOFIA", new RuntimeSnapshot.CollectView(0, null, null, NOW, 0),
                "GATEWAY", new RuntimeSnapshot.CollectView(3, "-ERR", NOW, null, 0));
        RuntimeSnapshot failing = snapshot(NodeConnState.ONLINE, 1, NOW, List.of(), NOW, NOW, collect, null);
        AlarmConditions.Threshold three = new AlarmConditions.Threshold(AlarmType.ThresholdMode.ABSOLUTE, 3.0, 1.0, Set.of());
        assertThat(AlarmConditions.evaluate(AlarmType.STATUS_QUERY_FAILED, three, input(failing, List.of(), Set.of()))
                .observations().getFirst().triggered()).isTrue();
        List<AlarmConditions.Observation> tasks = AlarmConditions.evaluate(AlarmType.COLLECT_FAILURE, three,
                input(failing, List.of(), Set.of())).observations();
        assertThat(tasks).extracting(AlarmConditions.Observation::objectKey).containsExactlyInAnyOrder("SOFIA", "GATEWAY");
        assertThat(tasks).filteredOn(AlarmConditions.Observation::triggered).extracting(AlarmConditions.Observation::objectKey)
                .containsExactly("GATEWAY");
    }

    @Test
    void gatewaysUsePlatformJudgementAndNoregIsNormal() {
        List<Map<String, String>> gws = List.of(
                Map.of("name", "gw1", "profile", "external", "state", "FAIL_WAIT", "status", "DOWN"),
                Map.of("name", "gw2", "profile", "external", "state", "NOREG", "status", "UP"));
        List<AlarmConditions.Observation> obs = AlarmConditions.evaluate(AlarmType.GATEWAY_ABNORMAL, NONE,
                input(online(), gws, Set.of())).observations();
        assertThat(obs).extracting(AlarmConditions.Observation::objectKey).containsExactly("external/gw1", "external/gw2");
        assertThat(obs).extracting(AlarmConditions.Observation::triggered).containsExactly(true, false);
        // 限定对象
        AlarmConditions.Threshold only = new AlarmConditions.Threshold(AlarmType.ThresholdMode.AUTO, null, null, Set.of("gw2"));
        assertThat(AlarmConditions.evaluate(AlarmType.GATEWAY_ABNORMAL, only, input(online(), gws, Set.of())).observations())
                .extracting(AlarmConditions.Observation::objectKey).containsExactly("external/gw2");
    }

    @Test
    void stoppedKnownProfilesAreAbnormal() {
        ProfileSummary internal = new ProfileSummary("internal", "sip:mod_sofia@1.2.3.4:5060", "1.2.3.4", 5060, "RUNNING (0)", 0, List.of(), 0);
        RuntimeSnapshot snap = snapshot(NodeConnState.ONLINE, 1, NOW, List.of(internal), NOW, NOW, Map.of(), null);
        List<AlarmConditions.Observation> obs = AlarmConditions.evaluate(AlarmType.PROFILE_ABNORMAL, NONE,
                input(snap, List.of(), Set.of("internal", "external"))).observations();
        assertThat(obs).extracting(AlarmConditions.Observation::objectKey).containsExactly("internal", "external");
        assertThat(obs).extracting(AlarmConditions.Observation::triggered).containsExactly(false, true);
    }
}
