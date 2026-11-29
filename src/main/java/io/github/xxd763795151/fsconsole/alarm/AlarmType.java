package io.github.xxd763795151.fsconsole.alarm;

import java.util.List;

/**
 * 告警类型。全部条件只读取平台内存中的运行态（连接状态、后台采集结果、命令通道统计），不为评估告警下发 ESL 命令。
 * 布尔类条件（numeric=false）观测值为 1 / 0；数值类条件观测值达到阈值触发，低于恢复值（缺省为阈值）恢复。
 */
public enum AlarmType {
    NODE_OFFLINE("节点离线", "节点", false, List.of(ThresholdMode.NONE), null, null, 60,
            "ESL 连接处于连接中 / 重连中 / 已断开（认证失败另见 ESL 认证失败）"),
    AUTH_FAILED("ESL 认证失败", "节点", false, List.of(ThresholdMode.NONE), null, null, 0,
            "ESL 认证失败或被 ACL 拒绝，平台不会自动重试"),
    STATUS_QUERY_FAILED("状态查询失败", "节点", true, List.of(ThresholdMode.ABSOLUTE), 3.0, 1.0, 0,
            "基础状态采集（status）连续失败次数"),
    COLLECT_FAILURE("后台采集失败", "采集任务", true, List.of(ThresholdMode.ABSOLUTE), 3.0, 1.0, 0,
            "Channel 计数 / Sofia / 网关 / 能力探测采集连续失败次数，每个采集任务单独告警"),
    GATEWAY_ABNORMAL("网关异常", "网关", false, List.of(ThresholdMode.AUTO), null, null, 120,
            "按平台网关判定：注册失败 / 超时 / 过期或 ping 不可达；NOREG（不注册）不视为异常"),
    PROFILE_ABNORMAL("Profile 异常", "Profile", false, List.of(ThresholdMode.NONE), null, null, 60,
            "Profile 状态不是 RUNNING，或曾运行的 Profile 已不在运行"),
    CHANNEL_THRESHOLD("Channel 数超阈值", "节点", true, List.of(ThresholdMode.PERCENT, ThresholdMode.ABSOLUTE), 80.0, 70.0, 60,
            "PERCENT：Channel 数占最大会话数的百分比；ABSOLUTE：Channel 数"),
    SPS_THRESHOLD("SPS 超阈值", "节点", true, List.of(ThresholdMode.PERCENT, ThresholdMode.ABSOLUTE), 80.0, 70.0, 60,
            "PERCENT：当前每秒新建会话数占上限的百分比；ABSOLUTE：每秒新建会话数"),
    API_TIMEOUT("ESL 命令失败率过高", "节点", true, List.of(ThresholdMode.PERCENT), 20.0, 10.0, 120,
            "最近 100 次 ESL 命令中超时 / 断线等传输失败的百分比（样本少于 20 次时不评估）");

    /** 阈值模式：NONE 无阈值（布尔条件）；AUTO 使用平台内置判定；ABSOLUTE 绝对值；PERCENT 百分比。 */
    public enum ThresholdMode { NONE, AUTO, ABSOLUTE, PERCENT }

    private final String label;
    private final String objectKind;
    private final boolean numeric;
    private final List<ThresholdMode> modes;
    private final Double defaultThreshold;
    private final Double defaultRecovery;
    private final int defaultDurationSec;
    private final String description;

    AlarmType(String label, String objectKind, boolean numeric, List<ThresholdMode> modes, Double defaultThreshold,
              Double defaultRecovery, int defaultDurationSec, String description) {
        this.label = label;
        this.objectKind = objectKind;
        this.numeric = numeric;
        this.modes = modes;
        this.defaultThreshold = defaultThreshold;
        this.defaultRecovery = defaultRecovery;
        this.defaultDurationSec = defaultDurationSec;
        this.description = description;
    }

    public String label() {
        return label;
    }

    public String objectKind() {
        return objectKind;
    }

    public boolean numeric() {
        return numeric;
    }

    public List<ThresholdMode> modes() {
        return modes;
    }

    public Double defaultThreshold() {
        return defaultThreshold;
    }

    public Double defaultRecovery() {
        return defaultRecovery;
    }

    public int defaultDurationSec() {
        return defaultDurationSec;
    }

    public String description() {
        return description;
    }

    /** 观测对象是网关 / Profile 时可在规则参数中限定对象名。 */
    public boolean objectFilterable() {
        return this == GATEWAY_ABNORMAL || this == PROFILE_ABNORMAL;
    }
}
