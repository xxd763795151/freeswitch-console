package io.github.xxd763795151.fsconsole.siptest;

import java.util.Map;

/**
 * FreeSWITCH 挂断原因 / originate 失败原因的中文说明。
 */
final class HangupCauses {

    private static final Map<String, String> TEXT = Map.ofEntries(
            Map.entry("NORMAL_CLEARING", "正常挂断"),
            Map.entry("NO_ANSWER", "无人接听（振铃超时）"),
            Map.entry("NO_USER_RESPONSE", "终端无响应"),
            Map.entry("USER_BUSY", "终端忙或拒接"),
            Map.entry("CALL_REJECTED", "终端拒接"),
            Map.entry("ORIGINATOR_CANCEL", "呼叫被取消"),
            Map.entry("MANAGER_REQUEST", "被平台挂断"),
            Map.entry("ALLOTTED_TIMEOUT", "达到最大测试时长"),
            Map.entry("SUBSCRIBER_ABSENT", "终端不可达"),
            Map.entry("USER_NOT_REGISTERED", "终端未注册"),
            Map.entry("DESTINATION_OUT_OF_ORDER", "终端不可达"),
            Map.entry("NETWORK_OUT_OF_ORDER", "网络不可达"),
            Map.entry("RECOVERY_ON_TIMER_EXPIRE", "终端无响应（SIP 超时）"),
            Map.entry("NORMAL_TEMPORARY_FAILURE", "临时故障"),
            Map.entry("UNALLOCATED_NUMBER", "号码不存在"),
            Map.entry("NO_ROUTE_DESTINATION", "无可用路由"),
            Map.entry("INCOMPATIBLE_DESTINATION", "终端不兼容（编解码或媒体协商失败）"),
            Map.entry("BEARERCAPABILITY_NOTAVAIL", "媒体能力不可用"),
            Map.entry("MEDIA_TIMEOUT", "媒体超时（未收到 RTP）"),
            Map.entry("INVALID_GATEWAY", "无效网关"),
            Map.entry("INVALID_PROFILE", "Profile 不存在或未运行"),
            Map.entry("CHAN_NOT_IMPLEMENTED", "节点不支持该呼叫类型"),
            Map.entry("SERVICE_UNAVAILABLE", "服务不可用"),
            Map.entry("SYSTEM_SHUTDOWN", "节点正在关闭"),
            Map.entry("LOSE_RACE", "呼叫被其他终端应答"),
            Map.entry("PROGRESS_TIMEOUT", "振铃前超时"),
            Map.entry("GATEWAY_DOWN", "网关不可用"));

    private HangupCauses() {
    }

    /** 例如 “终端拒接（CALL_REJECTED）”。 */
    static String describe(String cause) {
        if (cause == null || cause.isBlank()) {
            return "未知原因";
        }
        String c = cause.trim();
        String text = TEXT.get(c);
        return text == null ? c : text + "（" + c + "）";
    }
}
