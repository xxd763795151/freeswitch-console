package io.github.xxd763795151.fsconsole.esl;

public enum CommandPriority {
    /** 用户发起的查询与操作。 */
    INTERACTIVE,
    /** 后台定时采集。 */
    COLLECT
}
