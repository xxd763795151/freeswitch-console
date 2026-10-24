package io.github.xxd763795151.fsconsole.siptest;

/**
 * 测试进行到的阶段。只表示“已到达”的阶段，结束后保留最后到达的阶段，便于说明失败发生在哪一步。
 */
public enum SipTestPhase {
    /** originate 命令已提交，尚未收到呼叫进展。 */
    SUBMITTED,
    /** A 端振铃（节点上报 PROGRESS 时）。 */
    RINGING_A,
    ANSWERED_A,
    PLAYING,
    /** 播放流程已完成（FreeSWITCH 报告 FILE PLAYED）。 */
    PLAYED,
    /** A 端已接听，正在呼叫 B 端。 */
    CALLING_B,
    RINGING_B,
    ANSWERED_B,
    BRIDGED
}
