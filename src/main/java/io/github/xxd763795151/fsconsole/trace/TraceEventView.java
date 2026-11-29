package io.github.xxd763795151.fsconsole.trace;

import io.github.xxd763795151.esl.event.EslEvent;
import io.github.xxd763795151.fsconsole.common.MaskUtils;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 平台采集到的一条 Channel 事件（只保留白名单内的头，敏感字段脱敏，总长度受限）。
 *
 * @param eventTime FreeSWITCH 事件时间（Event-Date-Timestamp），缺失时为 null
 * @param headers   白名单内的事件头
 */
public record TraceEventView(long seq, Instant receivedAt, Instant eventTime, String eventName, String uniqueId,
                             String callUuid, String direction, String channelName, String callerNumber,
                             String destinationNumber, String answerState, String hangupCause, String otherLegUuid,
                             Map<String, String> headers, boolean headersTruncated) {

    /** 保留的事件头前缀（其余如完整变量表不保留，避免单条事件过大与无关敏感数据）。 */
    private static final List<String> KEEP_PREFIXES = List.of("Event-Name", "Event-Date-", "Core-UUID", "FreeSWITCH-Hostname",
            "Unique-ID", "Channel-", "Call-Direction", "Answer-State", "Caller-", "Other-Leg-", "Other-Type",
            "Hangup-Cause", "Bridge-", "variable_sip_", "variable_rtp_", "variable_hangup_", "variable_endpoint_disposition",
            "variable_originate_disposition", "variable_read_codec", "variable_write_codec", "variable_duration",
            "variable_billsec", "variable_progresssec", "variable_answersec", "variable_waitsec", "variable_last_bridge_");

    static TraceEventView of(long seq, EslEvent e, int maxChars) {
        Map<String, String> raw = e.headers().toMap();
        Map<String, String> kept = new LinkedHashMap<>();
        raw.forEach((k, v) -> {
            for (String p : KEEP_PREFIXES) {
                if (k.startsWith(p)) {
                    kept.put(k, v);
                    break;
                }
            }
        });
        Map<String, Object> masked = MaskUtils.maskSensitiveValues(kept);
        Map<String, String> limited = new LinkedHashMap<>();
        int used = 0;
        boolean truncated = false;
        for (Map.Entry<String, Object> en : masked.entrySet()) {
            String v = en.getValue() == null ? "" : String.valueOf(en.getValue());
            int size = en.getKey().length() + v.length();
            if (used + size > maxChars) {
                truncated = true;
                continue;
            }
            limited.put(en.getKey(), v);
            used += size;
        }
        return new TraceEventView(seq, Instant.now(), eventTime(raw.get("Event-Date-Timestamp")), e.name(),
                raw.get("Unique-ID"), raw.get("Channel-Call-UUID"), raw.get("Call-Direction"), raw.get("Channel-Name"),
                raw.get("Caller-Caller-ID-Number"), raw.get("Caller-Destination-Number"), raw.get("Answer-State"),
                raw.get("Hangup-Cause"), raw.get("Other-Leg-Unique-ID"), limited, truncated);
    }

    /** Event-Date-Timestamp 为微秒。 */
    private static Instant eventTime(String micros) {
        if (micros == null || micros.isBlank()) {
            return null;
        }
        try {
            long us = Long.parseLong(micros.trim());
            return Instant.ofEpochSecond(us / 1_000_000, (us % 1_000_000) * 1000);
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
