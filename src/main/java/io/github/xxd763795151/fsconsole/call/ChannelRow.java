package io.github.xxd763795151.fsconsole.call;

import java.util.Map;

/**
 * 实时 Channel 列表行。fields 保留 FreeSWITCH 返回的全部列，前端按实际可获取的字段动态展示。
 *
 * @param durationSeconds 自创建起的时长
 * @param profile         从 Channel 名称推断的 SIP Profile
 * @param gateway         从 Channel 名称推断的网关（sofia/gateway/NAME/...）
 */
public record ChannelRow(long nodeId, String nodeName, String uuid, String direction, String state, String callState,
                         String callerNumber, String callerName, String destination, String createdAt,
                         Long createdEpoch, Long durationSeconds, String name, String profile, String gateway,
                         String readCodec, String writeCodec, String callUuid, String application,
                         Map<String, String> fields) {
}
