package io.github.xxd763795151.fsconsole.alarm;

import io.github.xxd763795151.fsconsole.alarm.AlarmTrack.Action;
import io.github.xxd763795151.fsconsole.alarm.AlarmTrack.State;
import io.github.xxd763795151.fsconsole.alarm.AlarmTrack.Transition;
import org.junit.jupiter.api.Test;

import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class AlarmTrackTest {

    private static final Instant T0 = Instant.parse("2026-10-26T00:00:00Z");

    private static AlarmConditions.Observation bad() {
        return new AlarmConditions.Observation("-", 1, "异常", true, false, "x");
    }

    private static AlarmConditions.Observation good() {
        return new AlarmConditions.Observation("-", 0, "正常", false, true, "x");
    }

    /** 介于恢复值与阈值之间：既不触发也未恢复。 */
    private static AlarmConditions.Observation between() {
        return new AlarmConditions.Observation("-", 75, "75%", false, false, "x");
    }

    @Test
    void firesOnlyAfterDurationAndResolvesAfterRecoveryDebounce() {
        Transition t = AlarmTrack.next(null, null, null, bad(), 60, 30, false, T0);
        assertThat(t.state()).isEqualTo(State.PENDING);
        assertThat(t.action()).isEqualTo(Action.NONE);

        t = AlarmTrack.next(t.state(), t.pendingSince(), t.recoverySince(), bad(), 60, 30, false, T0.plusSeconds(59));
        assertThat(t.state()).isEqualTo(State.PENDING);
        t = AlarmTrack.next(t.state(), t.pendingSince(), t.recoverySince(), bad(), 60, 30, false, T0.plusSeconds(60));
        assertThat(t.action()).isEqualTo(Action.FIRE);
        assertThat(t.state()).isEqualTo(State.FIRING);
        assertThat(t.pendingSince()).isEqualTo(T0);

        // 恢复需持续 30 秒；中途再次异常则回到告警中
        t = AlarmTrack.next(t.state(), t.pendingSince(), t.recoverySince(), good(), 60, 30, false, T0.plusSeconds(100));
        assertThat(t.state()).isEqualTo(State.RECOVERING);
        t = AlarmTrack.next(t.state(), t.pendingSince(), t.recoverySince(), bad(), 60, 30, false, T0.plusSeconds(110));
        assertThat(t.state()).isEqualTo(State.FIRING);
        t = AlarmTrack.next(t.state(), t.pendingSince(), t.recoverySince(), good(), 60, 30, false, T0.plusSeconds(120));
        t = AlarmTrack.next(t.state(), t.pendingSince(), t.recoverySince(), good(), 60, 30, false, T0.plusSeconds(149));
        assertThat(t.state()).isEqualTo(State.RECOVERING);
        t = AlarmTrack.next(t.state(), t.pendingSince(), t.recoverySince(), good(), 60, 30, false, T0.plusSeconds(150));
        assertThat(t.action()).isEqualTo(Action.RESOLVE);
        assertThat(t.state()).isNull();
    }

    @Test
    void pendingIsClearedWhenConditionStops() {
        Transition t = AlarmTrack.next(null, null, null, bad(), 60, 0, false, T0);
        t = AlarmTrack.next(t.state(), t.pendingSince(), t.recoverySince(), good(), 60, 0, false, T0.plusSeconds(10));
        assertThat(t.state()).isNull();
        assertThat(t.action()).isEqualTo(Action.NONE);
    }

    @Test
    void zeroDurationFiresImmediatelyAndZeroRecoveryResolvesImmediately() {
        Transition t = AlarmTrack.next(null, null, null, bad(), 0, 0, false, T0);
        assertThat(t.action()).isEqualTo(Action.FIRE);
        t = AlarmTrack.next(t.state(), t.pendingSince(), t.recoverySince(), good(), 0, 0, false, T0.plusSeconds(1));
        assertThat(t.action()).isEqualTo(Action.RESOLVE);
    }

    @Test
    void hysteresisKeepsAlarmBetweenRecoveryAndThreshold() {
        Transition t = AlarmTrack.next(State.FIRING, T0, null, between(), 0, 0, false, T0.plusSeconds(5));
        assertThat(t.state()).isEqualTo(State.FIRING);
        assertThat(t.action()).isEqualTo(Action.NONE);
        // 未在告警中时，介于两者之间不会开始计时
        assertThat(AlarmTrack.next(null, null, null, between(), 0, 0, false, T0).state()).isNull();
    }

    @Test
    void maintenanceSuppressesNewAlarmsButLetsActiveOnesRecover() {
        assertThat(AlarmTrack.next(null, null, null, bad(), 0, 0, true, T0).action()).isEqualTo(Action.NONE);
        Transition pending = AlarmTrack.next(State.PENDING, T0, null, bad(), 60, 0, true, T0.plusSeconds(120));
        assertThat(pending.state()).isNull();
        assertThat(AlarmTrack.next(State.FIRING, T0, null, bad(), 60, 0, true, T0.plusSeconds(120)).state()).isEqualTo(State.FIRING);
        assertThat(AlarmTrack.next(State.FIRING, T0, null, good(), 60, 0, true, T0.plusSeconds(120)).action()).isEqualTo(Action.RESOLVE);
    }
}
