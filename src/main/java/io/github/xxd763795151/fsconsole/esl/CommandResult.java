package io.github.xxd763795151.fsconsole.esl;

import java.time.Instant;

/**
 * ESL 命令执行结果。ok 表示 FreeSWITCH 返回的不是 -ERR / -USAGE；传输层错误以异常形式抛出。
 *
 * @param truncated 结果超过最大长度被截断
 * @param cached    来自缓存
 * @param jobUuid   bgapi 的 Job-UUID（此时 body 为提交回执，最终结果通过 BACKGROUND_JOB 获得）
 */
public record CommandResult(long nodeId, String command, boolean ok, String body, boolean truncated,
                            long durationMs, boolean cached, String jobUuid, Instant executedAt) {

    CommandResult asCached() {
        return new CommandResult(nodeId, command, ok, body, truncated, durationMs, true, jobUuid, executedAt);
    }

    /** 去掉首尾空白的结果文本。 */
    public String text() {
        return body == null ? "" : body.trim();
    }
}
