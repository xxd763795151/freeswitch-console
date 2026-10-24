package io.github.xxd763795151.fsconsole.esl.parser;

/**
 * FreeSWITCH 运行状态（来自 status 命令或 HEARTBEAT 事件）。无法解析的字段为 null。
 */
public record StatusInfo(Long uptimeSeconds, String version, Boolean ready, Long sessionsSinceStartup,
                         Integer sessions, Integer sessionsPeak, Integer sessionsPeak5min,
                         Integer sps, Integer spsMax, Integer spsPeak, Integer spsPeak5min,
                         Integer maxSessions, Double idleCpu) {
}
