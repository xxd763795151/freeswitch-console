package io.github.xxd763795151.fsconsole.diagnose;

import io.github.xxd763795151.fsconsole.collector.GatewayHealth;
import io.github.xxd763795151.fsconsole.collector.NodeRuntimeCache;
import io.github.xxd763795151.fsconsole.collector.RuntimeSnapshot;
import io.github.xxd763795151.fsconsole.esl.CommandResult;
import io.github.xxd763795151.fsconsole.esl.EslCommandGateway;
import io.github.xxd763795151.fsconsole.esl.parser.ModuleParser;
import io.github.xxd763795151.fsconsole.esl.parser.SofiaParser;
import io.github.xxd763795151.fsconsole.esl.parser.SofiaParser.ProfileSummary;
import io.github.xxd763795151.fsconsole.esl.parser.StatusInfo;
import io.github.xxd763795151.fsconsole.esl.parser.StatusParser;
import io.github.xxd763795151.fsconsole.node.dto.NodeInfo;
import io.github.xxd763795151.fsconsole.system.setting.Setting;
import io.github.xxd763795151.fsconsole.system.setting.SettingsService;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.Supplier;

/**
 * 节点健康检查。多数检查项读取运行态缓存，只对状态、模块（缓存缺失时）、Profile、网关做少量新鲜只读查询；
 * 受单次诊断预算（命令数 / 时长 / 返回大小）与单节点诊断并发限制约束，不执行任何状态变更命令。
 */
@Service
public class HealthCheckService {

    private final EslCommandGateway gateway;
    private final NodeRuntimeCache runtimeCache;
    private final SettingsService settings;
    private final DiagnoseLimiter limiter;

    public HealthCheckService(EslCommandGateway gateway, NodeRuntimeCache runtimeCache, SettingsService settings,
                              DiagnoseLimiter limiter) {
        this.gateway = gateway;
        this.runtimeCache = runtimeCache;
        this.settings = settings;
        this.limiter = limiter;
    }

    public enum CheckResult { PASS, WARN, FAIL, SKIP, UNKNOWN }

    /**
     * @param reason     异常原因（正常时为空）
     * @param suggestion 建议处理方式（正常时为空）
     */
    public record CheckItem(String key, String name, CheckResult result, long durationMs, String detail,
                            String reason, String suggestion) {
    }

    public record HealthReport(long nodeId, String nodeName, Instant checkedAt, long durationMs, int commandCount,
                               boolean truncated, CheckResult overall, String summary, List<CheckItem> items) {
    }

    public HealthReport check(NodeInfo node) {
        try (DiagnoseLimiter.Permit ignored = limiter.acquire(node.id(), node.name())) {
            return run(node);
        }
    }

    private HealthReport run(NodeInfo node) {
        long start = System.nanoTime();
        DiagnoseBudget budget = new DiagnoseBudget(gateway, node.id(), settings.intValue(Setting.DIAGNOSE_MAX_COMMANDS),
                Duration.ofSeconds(settings.intValue(Setting.DIAGNOSE_MAX_DURATION_SEC)),
                settings.intValue(Setting.DIAGNOSE_MAX_RESULT_CHARS));
        RuntimeSnapshot snap = runtimeCache.snapshot(node.id());
        List<CheckItem> items = new ArrayList<>();
        Context ctx = new Context();

        items.add(timed("ESL", "ESL 连接", () -> esl(snap)));
        if (!snap.online()) {
            for (String[] k : new String[][]{{"STATUS", "FreeSWITCH 运行状态"}, {"CAPACITY", "会话容量"},
                    {"SPS", "会话创建速率"}, {"SOFIA", "Sofia 模块"}, {"KEY_MODULES", "关键模块"},
                    {"PROFILES", "SIP Profile"}, {"GATEWAYS", "网关状态"}}) {
                items.add(new CheckItem(k[0], k[1], CheckResult.SKIP, 0, null, "ESL 未连接，无法检查", null));
            }
        } else {
            items.add(timed("STATUS", "FreeSWITCH 运行状态", () -> status(budget, ctx)));
            items.add(timed("CAPACITY", "会话容量", () -> capacity(ctx.status)));
            items.add(timed("SPS", "会话创建速率", () -> sps(ctx.status)));
            items.add(timed("SOFIA", "Sofia 模块", () -> sofia(budget, ctx, snap)));
            items.add(timed("KEY_MODULES", "关键模块", () -> keyModules(ctx)));
            items.add(timed("PROFILES", "SIP Profile", () -> profiles(budget, ctx, node)));
            items.add(timed("GATEWAYS", "网关状态", () -> gateways(budget, ctx, node)));
        }
        items.add(timed("COLLECT", "后台采集", () -> collect(snap)));
        items.add(timed("ESL_PERF", "ESL 命令耗时与错误率", () -> eslPerf(snap)));

        CheckResult overall = CheckResult.PASS;
        int pass = 0;
        int warn = 0;
        int fail = 0;
        int other = 0;
        for (CheckItem i : items) {
            switch (i.result()) {
                case PASS -> pass++;
                case WARN -> warn++;
                case FAIL -> fail++;
                default -> other++;
            }
        }
        if (fail > 0) {
            overall = CheckResult.FAIL;
        } else if (warn > 0 || items.stream().anyMatch(i -> i.result() == CheckResult.UNKNOWN)) {
            overall = CheckResult.WARN;
        }
        String summary = "通过 " + pass + " 项，警告 " + warn + " 项，失败 " + fail + " 项"
                + (other > 0 ? "，跳过 / 未完成 " + other + " 项" : "");
        return new HealthReport(node.id(), node.name(), Instant.now(), (System.nanoTime() - start) / 1_000_000,
                budget.used(), budget.truncated(), overall, summary, items);
    }

    /** 单次检查中各检查项共享的数据。 */
    private static final class Context {
        StatusInfo status;
        Set<String> modules;
        boolean sofiaLoaded;
    }

    private static CheckItem timed(String key, String name, Supplier<Partial> check) {
        long start = System.nanoTime();
        Partial p;
        try {
            p = check.get();
        } catch (DiagnoseBudget.Exhausted e) {
            p = new Partial(CheckResult.UNKNOWN, null, e.getMessage(), "调大诊断参数或稍后重试");
        } catch (RuntimeException e) {
            p = new Partial(CheckResult.FAIL, null, e.getMessage(), "检查节点连接与命令超时设置后重试");
        }
        return new CheckItem(key, name, p.result, (System.nanoTime() - start) / 1_000_000, p.detail, p.reason, p.suggestion);
    }

    private record Partial(CheckResult result, String detail, String reason, String suggestion) {
        static Partial pass(String detail) {
            return new Partial(CheckResult.PASS, detail, null, null);
        }
    }

    // ------------------------------------------------------------------ checks

    private Partial esl(RuntimeSnapshot snap) {
        var c = snap.connection();
        if (!snap.online()) {
            return new Partial(CheckResult.FAIL, "当前状态：" + c.state(), c.lastError() == null ? "命令连接不可用" : c.lastError(),
                    "检查网络连通性、ESL 端口、密码与 event_socket ACL 配置");
        }
        if (!c.eventOnline()) {
            return new Partial(CheckResult.WARN, "命令连接在线", "基础事件连接未就绪，网关状态变化可能无法及时感知",
                    "检查 event_socket 连接数限制或稍后重连");
        }
        return Partial.pass("命令连接与事件连接均在线，累计重连 " + c.reconnectCount() + " 次");
    }

    private Partial status(DiagnoseBudget budget, Context ctx) {
        CommandResult r = budget.run("status", false);
        if (!r.ok()) {
            return new Partial(CheckResult.FAIL, null, "status 执行失败：" + r.text(), "确认节点已加载 mod_commands");
        }
        StatusInfo s = StatusParser.parse(r.body());
        ctx.status = s;
        if (Boolean.FALSE.equals(s.ready())) {
            return new Partial(CheckResult.FAIL, r.text(), "FreeSWITCH 报告未就绪（not ready）", "检查 FreeSWITCH 启动日志");
        }
        return Partial.pass("运行时长 " + (s.uptimeSeconds() == null ? "-" : s.uptimeSeconds() + " 秒")
                + "，版本 " + (s.version() == null ? "-" : s.version()));
    }

    private static Partial capacity(StatusInfo s) {
        if (s == null || s.sessions() == null || s.maxSessions() == null || s.maxSessions() <= 0) {
            return new Partial(CheckResult.SKIP, null, "未获取到会话数或最大会话限制", null);
        }
        double ratio = (double) s.sessions() / s.maxSessions();
        String detail = "当前会话 " + s.sessions() + " / 最大 " + s.maxSessions() + "（" + Math.round(ratio * 100) + "%）";
        if (ratio >= 0.95) {
            return new Partial(CheckResult.FAIL, detail, "会话数接近上限，新呼叫可能被拒绝", "确认业务量或调整 max-sessions");
        }
        if (ratio >= 0.8) {
            return new Partial(CheckResult.WARN, detail, "会话数超过上限的 80%", "关注业务峰值，必要时扩容或调整 max-sessions");
        }
        return Partial.pass(detail);
    }

    private static Partial sps(StatusInfo s) {
        if (s == null || s.sps() == null || s.spsMax() == null || s.spsMax() <= 0) {
            return new Partial(CheckResult.SKIP, null, "未获取到 SPS 或 SPS 上限", null);
        }
        double ratio = (double) s.sps() / s.spsMax();
        String detail = "当前 SPS " + s.sps() + " / 上限 " + s.spsMax();
        if (ratio >= 0.8) {
            return new Partial(CheckResult.WARN, detail, "会话创建速率接近上限", "确认是否存在呼叫风暴，必要时调整 sessions-per-second");
        }
        return Partial.pass(detail);
    }

    private Partial sofia(DiagnoseBudget budget, Context ctx, RuntimeSnapshot snap) {
        Set<String> modules = snap.modules() == null ? null : new HashSet<>(snap.modules());
        String source = "能力探测缓存";
        if (modules == null) {
            CommandResult r = budget.run("show modules as json", true);
            if (!r.ok() || r.truncated()) {
                return new Partial(CheckResult.UNKNOWN, null, "模块列表不可用或被截断", "稍后重试");
            }
            modules = new HashSet<>(ModuleParser.parse(r.body()).stream().map(ModuleParser.ModuleInfo::name).toList());
            source = "实时查询";
        }
        ctx.modules = modules;
        ctx.sofiaLoaded = modules.contains("mod_sofia");
        if (!ctx.sofiaLoaded) {
            return new Partial(CheckResult.WARN, "数据来源：" + source, "未加载 mod_sofia，SIP 功能不可用",
                    "若该节点承载 SIP 业务，请加载 mod_sofia；否则可忽略");
        }
        return Partial.pass("mod_sofia 已加载（数据来源：" + source + "）");
    }

    private Partial keyModules(Context ctx) {
        if (ctx.modules == null) {
            return new Partial(CheckResult.UNKNOWN, null, "未获取到模块列表", null);
        }
        List<String> missing = settings.list(Setting.DIAGNOSE_KEY_MODULES).stream()
                .filter(m -> !ctx.modules.contains(m)).toList();
        if (!missing.isEmpty()) {
            return new Partial(CheckResult.WARN, "已加载 " + ctx.modules.size() + " 个模块", "未加载：" + String.join("、", missing),
                    "确认这些模块是否为该节点所需（关键模块列表可在系统设置中调整）");
        }
        return Partial.pass("关键模块均已加载（共 " + ctx.modules.size() + " 个模块）");
    }

    private Partial profiles(DiagnoseBudget budget, Context ctx, NodeInfo node) {
        if (!ctx.sofiaLoaded) {
            return new Partial(CheckResult.SKIP, null, "未加载 mod_sofia", null);
        }
        CommandResult r = budget.run("sofia xmlstatus", true);
        if (!r.ok()) {
            return new Partial(CheckResult.FAIL, null, "sofia xmlstatus 执行失败：" + r.text(), "检查 mod_sofia 状态");
        }
        List<ProfileSummary> list = SofiaParser.profiles(r.body());
        runtimeCache.updateProfiles(node.id(), list);
        if (list.isEmpty()) {
            return new Partial(CheckResult.WARN, null, "没有运行中的 Profile", "确认 Sofia 配置或在 Profile 页面启动所需 Profile");
        }
        List<String> bad = list.stream().filter(p -> p.state() == null || !p.state().startsWith("RUNNING"))
                .map(p -> p.name() + "(" + p.state() + ")").toList();
        String detail = list.size() + " 个 Profile：" + String.join("、", list.stream().map(ProfileSummary::name).toList());
        if (!bad.isEmpty()) {
            return new Partial(CheckResult.FAIL, detail, "状态异常：" + String.join("、", bad), "查看该 Profile 的日志，必要时重新扫描或重启");
        }
        return Partial.pass(detail);
    }

    private Partial gateways(DiagnoseBudget budget, Context ctx, NodeInfo node) {
        if (!ctx.sofiaLoaded) {
            return new Partial(CheckResult.SKIP, null, "未加载 mod_sofia", null);
        }
        CommandResult r = budget.run("sofia xmlstatus gateway", true);
        if (!r.ok()) {
            return new Partial(CheckResult.FAIL, null, "查询网关失败：" + r.text(), "检查 mod_sofia 状态");
        }
        List<Map<String, String>> list = SofiaParser.gateways(r.body());
        runtimeCache.updateGateways(node.id(), list);
        List<String> abnormal = list.stream().filter(GatewayHealth::abnormal)
                .map(g -> g.get("profile") + "::" + g.get("name") + "(" + g.get("state") + "/" + g.get("status") + ")").toList();
        long noreg = list.stream().filter(g -> "NOREG".equals(g.get("state"))).count();
        String detail = list.size() + " 个网关" + (noreg > 0 ? "，其中 " + noreg + " 个为 NOREG（配置为不注册，视为正常）" : "");
        if (!abnormal.isEmpty()) {
            return new Partial(CheckResult.WARN, detail, "异常网关：" + String.join("、", abnormal),
                    "在网关诊断中查看最近状态变化与失败原因；确认对端地址、认证信息与网络");
        }
        return Partial.pass(detail);
    }

    private static Partial collect(RuntimeSnapshot snap) {
        List<String> failing = new ArrayList<>();
        snap.collect().forEach((task, v) -> {
            if (v.consecutiveFailures() >= 3) {
                failing.add(task + " 连续失败 " + v.consecutiveFailures() + " 次（" + v.lastError() + "）");
            }
        });
        if (!failing.isEmpty()) {
            return new Partial(CheckResult.WARN, null, String.join("；", failing), "检查节点负载与命令超时设置");
        }
        if (snap.dataIncomplete()) {
            return new Partial(CheckResult.WARN, null, "事件队列曾积压丢弃，部分运行态数据可能不完整", "等待下一次全量采集后自动恢复");
        }
        return Partial.pass(snap.collect().isEmpty() ? "尚无采集记录" : "各采集任务正常");
    }

    private static Partial eslPerf(RuntimeSnapshot snap) {
        var lane = snap.lane();
        String detail = "平均耗时 " + lane.avgLatencyMs() + " ms，最近错误率 " + Math.round(lane.recentErrorRate() * 100)
                + "%，排队 " + lane.queued();
        if (lane.recentErrorRate() > 0.2) {
            return new Partial(CheckResult.WARN, detail, "最近命令错误率超过 20%", "查看命令历史与实时日志中的错误");
        }
        if (lane.avgLatencyMs() > 2000) {
            return new Partial(CheckResult.WARN, detail, "命令平均耗时超过 2 秒", "检查节点负载、网络延迟与重查询频率");
        }
        return Partial.pass(detail);
    }
}
