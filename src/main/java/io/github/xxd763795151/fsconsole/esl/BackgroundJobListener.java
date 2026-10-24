package io.github.xxd763795151.fsconsole.esl;

import io.github.xxd763795151.esl.event.EslEvent;

/**
 * 接收命令连接上的 BACKGROUND_JOB 事件（bgapi 最终结果）。
 */
public interface BackgroundJobListener {

    void onBackgroundJob(long nodeId, EslEvent event);
}
