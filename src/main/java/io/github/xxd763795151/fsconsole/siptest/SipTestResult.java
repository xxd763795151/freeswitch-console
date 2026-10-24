package io.github.xxd763795151.fsconsole.siptest;

/**
 * 测试终态。
 */
public enum SipTestResult {
    /** 放音：完成指定次数播放；双终端：已建立桥接后正常结束。 */
    COMPLETED,
    /** 播放过程中终端挂断。 */
    INTERRUPTED,
    /** 用户手动结束。 */
    CANCELLED,
    /** 达到最大测试时长。 */
    TIMEOUT,
    FAILED,
    /** 连接中断或平台重启期间已结束，无法确认最终结果。 */
    UNKNOWN
}
