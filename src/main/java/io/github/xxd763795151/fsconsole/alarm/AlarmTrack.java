package io.github.xxd763795151.fsconsole.alarm;

import java.time.Instant;

/**
 * 单个 规则 + 节点 + 对象 的告警状态机（纯函数）：
 * 正常 → 待触发（条件持续满足 duration）→ 告警中 → 恢复中（恢复条件持续满足 recovery）→ 恢复。
 * 维护窗口内不进入待触发 / 告警（已在告警中的继续按条件恢复）。
 */
final class AlarmTrack {

    enum State { PENDING, FIRING, RECOVERING }

    enum Action { NONE, FIRE, RESOLVE }

    /**
     * @param state 下一状态；null 表示回到正常（不再跟踪）
     */
    record Transition(State state, Instant pendingSince, Instant recoverySince, Action action) {
    }

    private AlarmTrack() {
    }

    /**
     * @param state      当前状态；null 表示正常
     * @param suppressed 节点处于维护窗口
     */
    static Transition next(State state, Instant pendingSince, Instant recoverySince, AlarmConditions.Observation o,
                           int durationSec, int recoverySec, boolean suppressed, Instant now) {
        if (state == null) {
            if (!o.triggered() || suppressed) {
                return new Transition(null, null, null, Action.NONE);
            }
            return durationSec <= 0 ? new Transition(State.FIRING, now, null, Action.FIRE)
                    : new Transition(State.PENDING, now, null, Action.NONE);
        }
        return switch (state) {
            case PENDING -> {
                if (!o.triggered() || suppressed) {
                    yield new Transition(null, null, null, Action.NONE);
                }
                yield now.isBefore(pendingSince.plusSeconds(durationSec))
                        ? new Transition(State.PENDING, pendingSince, null, Action.NONE)
                        : new Transition(State.FIRING, pendingSince, null, Action.FIRE);
            }
            case FIRING -> {
                if (!o.recovered()) {
                    yield new Transition(State.FIRING, pendingSince, null, Action.NONE);
                }
                yield recoverySec <= 0 ? new Transition(null, null, null, Action.RESOLVE)
                        : new Transition(State.RECOVERING, pendingSince, now, Action.NONE);
            }
            case RECOVERING -> {
                if (!o.recovered()) {
                    yield new Transition(State.FIRING, pendingSince, null, Action.NONE);
                }
                yield now.isBefore(recoverySince.plusSeconds(recoverySec))
                        ? new Transition(State.RECOVERING, pendingSince, recoverySince, Action.NONE)
                        : new Transition(null, null, null, Action.RESOLVE);
            }
        };
    }
}
