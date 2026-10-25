package io.github.xxd763795151.fsconsole.diagnose;

import io.github.xxd763795151.fsconsole.call.CallService;
import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.Validators;
import io.github.xxd763795151.fsconsole.node.dto.NodeInfo;
import io.github.xxd763795151.fsconsole.trace.ChannelTraceService;
import io.github.xxd763795151.fsconsole.trace.TraceEventView;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 通话诊断：按 UUID 查询 Channel 是否存在、状态、SIP / Codec / 媒体变量、关联 Channel，
 * 并合并平台追踪会话已采集到的事件（挂断原因与 RTP 统计通常只在挂断事件中提供）。
 * 只执行一条只读命令（uuid_dump），受单节点诊断并发限制。
 */
@Service
public class CallDiagnoseService {

    private final CallService callService;
    private final ChannelTraceService traceService;
    private final DiagnoseLimiter limiter;

    public CallDiagnoseService(CallService callService, ChannelTraceService traceService, DiagnoseLimiter limiter) {
        this.callService = callService;
        this.traceService = traceService;
        this.limiter = limiter;
    }

    /**
     * @param exists     Channel 当前是否存在
     * @param detail     Channel 详情（不存在时为 null）
     * @param events     平台已采集到的事件（includeEvents=false 时为 null）
     * @param hangup     从已采集的挂断事件中得到的挂断原因与时长统计
     * @param rtpStats   从已采集的挂断事件中得到的 RTP 统计（进行中的通话通常没有）
     * @param related    关联 Channel（对端腿、桥接、同一呼叫的其他腿）
     * @param findings   诊断结论
     */
    public record CallDiagnosis(long nodeId, String nodeName, String uuid, Instant checkedAt, boolean exists,
                                CallService.ChannelDetail detail, List<TraceEventView> events, Map<String, String> hangup,
                                Map<String, String> rtpStats, List<String> related, List<String> findings) {
    }

    public CallDiagnosis diagnose(NodeInfo node, String uuid, boolean includeEvents) {
        Validators.uuid(uuid);
        try (DiagnoseLimiter.Permit ignored = limiter.acquire(node.id(), node.name())) {
            CallService.ChannelDetail detail = null;
            String missing = null;
            try {
                detail = callService.detail(node, uuid);
            } catch (BizException e) {
                if (e.getStatus() != HttpStatus.NOT_FOUND) {
                    throw e;
                }
                missing = e.getMessage();
            }
            List<TraceEventView> events = traceService.eventsOf(node.id(), uuid);
            Map<String, String> hangup = new LinkedHashMap<>();
            Map<String, String> rtp = new LinkedHashMap<>();
            Set<String> related = new LinkedHashSet<>();
            for (TraceEventView e : events) {
                if (e.uniqueId() != null && !uuid.equals(e.uniqueId())) {
                    related.add(e.uniqueId());
                }
                if (e.otherLegUuid() != null && !uuid.equals(e.otherLegUuid())) {
                    related.add(e.otherLegUuid());
                }
                if (!uuid.equals(e.uniqueId())) {
                    continue;
                }
                if ("CHANNEL_HANGUP_COMPLETE".equals(e.eventName()) || "CHANNEL_HANGUP".equals(e.eventName())) {
                    if (e.hangupCause() != null) {
                        hangup.put("Hangup-Cause", e.hangupCause());
                    }
                    e.headers().forEach((k, v) -> {
                        if (k.startsWith("variable_rtp_audio_") || k.startsWith("variable_rtp_video_")) {
                            rtp.put(k.substring("variable_".length()), v);
                        } else if (k.equals("variable_sip_hangup_disposition") || k.equals("variable_endpoint_disposition")
                                || k.equals("variable_duration") || k.equals("variable_billsec")
                                || k.equals("variable_hangup_cause_q850") || k.equals("variable_sip_term_status")) {
                            hangup.put(k.substring("variable_".length()), v);
                        }
                    });
                }
            }
            if (detail != null) {
                if (detail.otherLegUuid() != null && !detail.otherLegUuid().isEmpty()) {
                    related.add(detail.otherLegUuid());
                }
                if (detail.bridgeUuid() != null && !detail.bridgeUuid().isEmpty() && !uuid.equals(detail.bridgeUuid())) {
                    related.add(detail.bridgeUuid());
                }
                detail.rtp().forEach((k, v) -> {
                    if (k.contains("_in_") || k.contains("_out_")) {
                        rtp.putIfAbsent(k, String.valueOf(v));
                    }
                });
            }
            return new CallDiagnosis(node.id(), node.name(), uuid, Instant.now(), detail != null, detail,
                    includeEvents ? events : null, hangup, rtp, new ArrayList<>(related),
                    findings(detail, missing, events, hangup, rtp, includeEvents));
        }
    }

    private static List<String> findings(CallService.ChannelDetail d, String missing, List<TraceEventView> events,
                                         Map<String, String> hangup, Map<String, String> rtp, boolean includeEvents) {
        List<String> list = new ArrayList<>();
        if (d == null) {
            list.add("Channel 当前不存在（" + (missing == null ? "可能已结束" : missing) + "）");
        } else {
            list.add("Channel 存在，状态 " + d.state() + " / " + d.callState() + "，方向 " + d.direction());
            if (d.answeredAt() == null) {
                list.add("尚未应答");
            }
            if (d.readCodec() != null) {
                list.add("编解码：读 " + d.readCodec() + " / 写 " + d.writeCodec());
            }
        }
        if (events.isEmpty()) {
            list.add("平台没有采集到该 Channel 的事件：只有在通话追踪会话运行期间发生的事件才会被采集，不能查询历史事件");
        } else if (!includeEvents) {
            list.add("平台采集到 " + events.size() + " 条事件，但缺少 trace:view 权限，未展示事件明细");
        } else {
            list.add("平台采集到 " + events.size() + " 条事件");
        }
        if (hangup.containsKey("Hangup-Cause")) {
            list.add("挂断原因：" + hangup.get("Hangup-Cause"));
        } else if (d == null) {
            list.add("未采集到挂断事件，无法给出挂断原因");
        }
        if (rtp.isEmpty()) {
            list.add("没有可用的 RTP 统计（FreeSWITCH 通常在挂断时才填充 RTP 统计变量）");
        } else {
            String loss = rtp.get("rtp_audio_in_packet_loss_count");
            if (loss != null && !"0".equals(loss)) {
                list.add("入向音频丢包 " + loss + " 个");
            }
        }
        return list;
    }
}
