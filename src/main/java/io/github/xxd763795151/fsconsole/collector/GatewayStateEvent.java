package io.github.xxd763795151.fsconsole.collector;

import java.time.Instant;

/**
 * 平台收到的一次 sofia::gateway_state 事件（内存保留，不持久化）。
 *
 * @param pingStatus 网关 ping 状态（UP / DOWN 等，事件头 Ping-Status）
 * @param status     最近一次注册请求的 SIP 响应码（事件头 Status，可能为空）
 * @param phrase     响应原因短语（事件头 Phrase，可能为空）
 */
public record GatewayStateEvent(Instant at, String gateway, String state, String pingStatus, String status,
                                String phrase) {
}
