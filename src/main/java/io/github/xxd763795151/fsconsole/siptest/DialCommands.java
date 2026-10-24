package io.github.xxd763795151.fsconsole.siptest;

/**
 * 测试呼叫的 originate 命令构造。所有拼接进命令的值都已在上游校验（UUID、拨号串、音频地址、主叫信息），
 * 这里只负责组装，不再接收任意文本。
 * <p>
 * 最大测试时长通过 A 端接听时执行的 sched_hangup 由 FreeSWITCH 自身保证，平台连接中断时仍会结束测试。
 */
public final class DialCommands {

    /** A 端等待 B 端接听时听到的回铃音（逗号在 {} 变量中需转义）。 */
    static final String RINGBACK = "%(2000\\,4000\\,440\\,480)";

    private DialCommands() {
    }

    public record Leg(String uuid, String dialString, int ringTimeoutSec) {
    }

    public record CallerId(String name, String number) {
    }

    /** 呼叫 A 端，接听后播放 loops 次音频，播放完成后自然挂断。 */
    public static String playback(long taskId, Leg a, CallerId callerId, int maxDurationSec, AudioSource audio, int loops) {
        String app = loops == 1
                ? "&playback(" + audio.value() + ")"
                : "'&loop_playback(+" + loops + " " + audio.value() + ")'";
        return "originate {" + legVars(taskId, a, callerId) + "," + maxDuration(maxDurationSec) + "}"
                + a.dialString() + " " + app;
    }

    /** 先呼叫 A 端，A 接听后再呼叫 B 端并桥接；A 等待期间听回铃音，任一方挂断则另一方结束。 */
    public static String bridge(long taskId, Leg a, Leg b, CallerId callerId, int maxDurationSec) {
        return "originate {" + legVars(taskId, a, callerId) + "," + maxDuration(maxDurationSec)
                + ",ringback=" + RINGBACK + ",instant_ringback=true,hangup_after_bridge=true}"
                + a.dialString() + " &bridge({" + legVars(taskId, b, callerId) + "}" + b.dialString() + ")";
    }

    private static String legVars(long taskId, Leg leg, CallerId callerId) {
        return "origination_uuid=" + leg.uuid()
                + ",origination_caller_id_number=" + callerId.number()
                + ",origination_caller_id_name=" + callerId.name()
                + ",originate_timeout=" + leg.ringTimeoutSec()
                + ",ignore_early_media=true"
                + ",fsc_test_id=" + taskId;
    }

    private static String maxDuration(int seconds) {
        return "execute_on_answer='sched_hangup +" + seconds + " ALLOTTED_TIMEOUT'";
    }
}
