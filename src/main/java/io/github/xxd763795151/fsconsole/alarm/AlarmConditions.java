package io.github.xxd763795151.fsconsole.alarm;

import io.github.xxd763795151.fsconsole.collector.GatewayHealth;
import io.github.xxd763795151.fsconsole.collector.RuntimeSnapshot;
import io.github.xxd763795151.fsconsole.esl.LaneStats;
import io.github.xxd763795151.fsconsole.esl.NodeConnState;
import io.github.xxd763795151.fsconsole.esl.parser.SofiaParser.ProfileSummary;
import io.github.xxd763795151.fsconsole.esl.parser.StatusInfo;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 告警条件（纯函数）：由节点的内存运行态计算每个对象的观测值。数据缺失或过期时返回 missing，
 * 调用方不改变任何告警状态（不把“没有数据”当成“已恢复”或“异常”）。
 */
public final class AlarmConditions {

    /** 后台采集任务（STATUS 由“状态查询失败”单独告警）。 */
    static final List<String> COLLECT_TASKS = List.of("COUNT", "SOFIA", "GATEWAY", "CAPABILITY");
    /** API_TIMEOUT 至少需要的命令样本数。 */
    static final long MIN_COMMAND_SAMPLES = 20;

    private AlarmConditions() {
    }

    /**
     * 评估输入。数据时间戳为系统时间（运行态缓存按系统时间记录），与告警持续时间所用的业务时钟分开。
     *
     * @param knownProfiles 曾经运行过的 Profile（含告警中的 Profile）
     */
    public record Input(String nodeName, RuntimeSnapshot snapshot, List<Map<String, String>> gateways,
                        Set<String> knownProfiles, Duration statusMaxAge, Duration countMaxAge,
                        Duration profileMaxAge, Duration gatewayMaxAge, Instant systemNow) {
    }

    /** 规则中与条件判断有关的部分。 */
    public record Threshold(AlarmType.ThresholdMode mode, Double value, Double recovery, Set<String> objects) {
    }

    /**
     * 一个对象的观测。
     *
     * @param objectKey 对象标识（节点级为 "-"）
     * @param value     观测值（布尔条件为 1 / 0）
     * @param display   观测值的展示文本（含单位）
     */
    public record Observation(String objectKey, double value, String display, boolean triggered, boolean recovered,
                              String message) {
    }

    /** missing 为 true 时 observations 为空，reason 说明原因。 */
    public record Evaluation(boolean missing, String reason, List<Observation> observations) {

        static Evaluation missing(String reason) {
            return new Evaluation(true, reason, List.of());
        }

        static Evaluation of(List<Observation> observations) {
            return new Evaluation(false, null, observations);
        }
    }

    public static final String NODE_OBJECT = "-";

    public static Evaluation evaluate(AlarmType type, Threshold t, Input in) {
        RuntimeSnapshot snap = in.snapshot();
        NodeConnState state = snap.connection() == null ? null : snap.connection().state();
        switch (type) {
            case NODE_OFFLINE -> {
                if (state == null || state == NodeConnState.DISABLED) {
                    return Evaluation.missing("节点未启用");
                }
                boolean offline = state != NodeConnState.ONLINE && state != NodeConnState.AUTH_FAILED;
                return Evaluation.of(List.of(flag(NODE_OBJECT, offline, "节点 " + in.nodeName() + " ESL 连接" + stateLabel(state))));
            }
            case AUTH_FAILED -> {
                if (state == null || state == NodeConnState.DISABLED) {
                    return Evaluation.missing("节点未启用");
                }
                String err = snap.connection().lastError();
                return Evaluation.of(List.of(flag(NODE_OBJECT, state == NodeConnState.AUTH_FAILED,
                        "节点 " + in.nodeName() + " ESL 认证失败" + (err == null ? "" : "：" + err))));
            }
            default -> {
                // 其余条件依赖采集数据：节点不在线时数据不可用
            }
        }
        if (!snap.online()) {
            return Evaluation.missing("节点未连接，运行态数据不可用");
        }
        return switch (type) {
            case STATUS_QUERY_FAILED -> {
                RuntimeSnapshot.CollectView c = snap.collect().get("STATUS");
                if (c == null) {
                    yield Evaluation.missing("尚未执行状态采集");
                }
                yield Evaluation.of(List.of(numeric(NODE_OBJECT, c.consecutiveFailures(), c.consecutiveFailures() + " 次", t,
                        "节点 " + in.nodeName() + " 状态查询连续失败 " + c.consecutiveFailures() + " 次"
                                + (c.lastError() == null ? "" : "：" + c.lastError()))));
            }
            case COLLECT_FAILURE -> {
                List<Observation> list = new ArrayList<>();
                for (String task : COLLECT_TASKS) {
                    RuntimeSnapshot.CollectView c = snap.collect().get(task);
                    if (c != null) {
                        list.add(numeric(task, c.consecutiveFailures(), c.consecutiveFailures() + " 次", t,
                                "节点 " + in.nodeName() + " 采集任务 " + task + " 连续失败 " + c.consecutiveFailures() + " 次"
                                        + (c.lastError() == null ? "" : "：" + c.lastError())));
                    }
                }
                yield list.isEmpty() ? Evaluation.missing("尚未执行后台采集") : Evaluation.of(list);
            }
            case GATEWAY_ABNORMAL -> {
                if (stale(snap.gatewaysAt(), in.gatewayMaxAge(), in.systemNow())) {
                    yield Evaluation.missing("网关数据缺失或过期");
                }
                List<Observation> list = new ArrayList<>();
                for (Map<String, String> g : in.gateways()) {
                    String key = g.getOrDefault("profile", "") + "/" + g.getOrDefault("name", "");
                    if (!included(t, key, g.get("name"))) {
                        continue;
                    }
                    boolean abnormal = GatewayHealth.abnormal(g);
                    list.add(flag(key, abnormal, "网关 " + key + " 状态 " + g.getOrDefault("state", "-") + " / "
                            + g.getOrDefault("status", "-")));
                }
                yield Evaluation.of(list);
            }
            case PROFILE_ABNORMAL -> {
                if (stale(snap.profilesAt(), in.profileMaxAge(), in.systemNow())) {
                    yield Evaluation.missing("Profile 数据缺失或过期");
                }
                List<Observation> list = new ArrayList<>();
                Set<String> running = new LinkedHashSet<>();
                for (ProfileSummary p : snap.profiles()) {
                    running.add(p.name());
                    if (included(t, p.name(), p.name())) {
                        String st = p.state() == null ? "" : p.state();
                        boolean abnormal = !st.toUpperCase(Locale.ROOT).startsWith("RUNNING");
                        list.add(flag(p.name(), abnormal, "Profile " + p.name() + " 状态 " + (st.isEmpty() ? "-" : st)));
                    }
                }
                for (String name : in.knownProfiles()) {
                    if (!running.contains(name) && included(t, name, name)) {
                        list.add(flag(name, true, "Profile " + name + " 曾运行，当前未运行"));
                    }
                }
                yield Evaluation.of(list);
            }
            case CHANNEL_THRESHOLD -> {
                if (snap.channels() == null || stale(snap.countsAt(), in.countMaxAge(), in.systemNow())) {
                    yield Evaluation.missing("Channel 计数缺失或过期");
                }
                int channels = snap.channels();
                if (t.mode() == AlarmType.ThresholdMode.PERCENT) {
                    StatusInfo s = snap.status();
                    Integer max = s == null ? null : s.maxSessions();
                    if (max == null || max <= 0) {
                        yield Evaluation.missing("最大会话数未知，无法计算百分比");
                    }
                    double pct = channels * 100.0 / max;
                    yield Evaluation.of(List.of(numeric(NODE_OBJECT, pct, fmt(pct) + "%", t,
                            "节点 " + in.nodeName() + " Channel 数 " + channels + " / 最大会话数 " + max + "（" + fmt(pct) + "%）")));
                }
                yield Evaluation.of(List.of(numeric(NODE_OBJECT, channels, channels + " 个", t,
                        "节点 " + in.nodeName() + " Channel 数 " + channels)));
            }
            case SPS_THRESHOLD -> {
                StatusInfo s = snap.status();
                if (s == null || s.sps() == null || stale(snap.statusAt(), in.statusMaxAge(), in.systemNow())) {
                    yield Evaluation.missing("SPS 数据缺失或过期");
                }
                if (t.mode() == AlarmType.ThresholdMode.PERCENT) {
                    if (s.spsMax() == null || s.spsMax() <= 0) {
                        yield Evaluation.missing("SPS 上限未知，无法计算百分比");
                    }
                    double pct = s.sps() * 100.0 / s.spsMax();
                    yield Evaluation.of(List.of(numeric(NODE_OBJECT, pct, fmt(pct) + "%", t,
                            "节点 " + in.nodeName() + " SPS " + s.sps() + " / 上限 " + s.spsMax() + "（" + fmt(pct) + "%）")));
                }
                yield Evaluation.of(List.of(numeric(NODE_OBJECT, s.sps(), s.sps() + "/s", t,
                        "节点 " + in.nodeName() + " SPS " + s.sps())));
            }
            case API_TIMEOUT -> {
                LaneStats lane = snap.lane();
                if (lane == null || lane.executed() < MIN_COMMAND_SAMPLES) {
                    yield Evaluation.missing("ESL 命令样本不足");
                }
                double pct = lane.recentErrorRate() * 100;
                yield Evaluation.of(List.of(numeric(NODE_OBJECT, pct, fmt(pct) + "%", t,
                        "节点 " + in.nodeName() + " 最近 ESL 命令失败率 " + fmt(pct) + "%，平均耗时 " + fmt(lane.avgLatencyMs()) + " ms")));
            }
            default -> Evaluation.missing("不支持的告警类型");
        };
    }

    private static Observation flag(String key, boolean bad, String message) {
        return new Observation(key, bad ? 1 : 0, bad ? "异常" : "正常", bad, !bad, message);
    }

    private static Observation numeric(String key, double value, String display, Threshold t, String message) {
        double threshold = t.value() == null ? Double.MAX_VALUE : t.value();
        double recovery = t.recovery() == null ? threshold : t.recovery();
        return new Observation(key, value, display, value >= threshold, value < recovery, message);
    }

    private static boolean included(Threshold t, String key, String name) {
        Set<String> objects = t.objects();
        return objects == null || objects.isEmpty() || objects.contains(key) || name != null && objects.contains(name);
    }

    static boolean stale(Instant at, Duration maxAge, Instant now) {
        return at == null || at.plus(maxAge).isBefore(now);
    }

    private static String stateLabel(NodeConnState s) {
        return switch (s) {
            case CONNECTING -> "连接中";
            case RECONNECTING -> "断开，重连中";
            case OFFLINE -> "已断开";
            case ONLINE -> "正常";
            case AUTH_FAILED -> "认证失败";
            case DISABLED -> "已禁用";
        };
    }

    private static String fmt(double v) {
        return v == Math.rint(v) ? String.valueOf((long) v) : String.format(Locale.ROOT, "%.1f", v);
    }
}
