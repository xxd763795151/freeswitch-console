package io.github.xxd763795151.fsconsole.diagnose;

import io.github.xxd763795151.fsconsole.collector.GatewayHealth;
import io.github.xxd763795151.fsconsole.collector.GatewayStateEvent;
import io.github.xxd763795151.fsconsole.collector.NodeRuntimeCache;
import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.Validators;
import io.github.xxd763795151.fsconsole.node.dto.NodeInfo;
import io.github.xxd763795151.fsconsole.sip.SipService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 网关诊断：按 节点 + Profile + 名称 查询网关是否存在、运行状态与注册状态、所属 Profile 运行情况，
 * 并给出平台收到的最近状态变化（含注册失败的 SIP 响应码）。NOREG 表示配置为不注册，不判定为故障。
 * 最多执行两条只读命令，受单节点诊断并发限制。
 */
@Service
public class GatewayDiagnoseService {

    private static final Set<String> KEY_FIELDS = Set.of("proxy", "realm", "username", "from", "contact", "register",
            "expires", "freq", "ping", "pingfreq", "pingtime", "calls-in", "calls-out", "failed-calls-in",
            "failed-calls-out", "status", "state", "uptime-usec", "scheme");

    private final SipService sipService;
    private final NodeRuntimeCache runtimeCache;
    private final DiagnoseLimiter limiter;

    public GatewayDiagnoseService(SipService sipService, NodeRuntimeCache runtimeCache, DiagnoseLimiter limiter) {
        this.sipService = sipService;
        this.runtimeCache = runtimeCache;
        this.limiter = limiter;
    }

    /** 诊断结论级别：OK / INFO（正常但需说明，如 NOREG） / WARN / FAIL。 */
    public record Finding(String level, String message) {
    }

    /**
     * @param recentEvents 平台收到的最近状态变化（新的在前，仅保存在内存，平台重启后清空）
     */
    public record GatewayDiagnosis(long nodeId, String nodeName, String profile, String name, Instant checkedAt,
                                   boolean exists, String state, String status, String overall,
                                   Map<String, String> fields, String profileState, List<GatewayStateEvent> recentEvents,
                                   List<Finding> findings) {
    }

    public GatewayDiagnosis diagnose(NodeInfo node, String profile, String name) {
        Validators.gatewayName(name);
        if (StringUtils.hasText(profile)) {
            Validators.identifier(profile, "Profile");
        }
        try (DiagnoseLimiter.Permit ignored = limiter.acquire(node.id(), node.name())) {
            List<GatewayStateEvent> events = runtimeCache.gatewayEvents(node.id(), name).stream().limit(20).toList();
            List<Finding> findings = new ArrayList<>();
            SipService.GatewayRow gw;
            try {
                gw = sipService.gatewayDetail(node, profile, name, true);
            } catch (BizException e) {
                if (e.getStatus() != HttpStatus.NOT_FOUND) {
                    throw e;
                }
                findings.add(new Finding("FAIL", "网关不存在或不属于所选 Profile：" + e.getMessage()));
                findings.add(new Finding("INFO", "运行态删除（killgw）后的网关需重新扫描所属 Profile 才会恢复；持久化配置不在平台管理范围内"));
                return new GatewayDiagnosis(node.id(), node.name(), profile, name, Instant.now(), false, null, null,
                        "FAIL", Map.of(), null, events, findings);
            }
            Map<String, String> fields = new LinkedHashMap<>();
            gw.fields().forEach((k, v) -> {
                if (KEY_FIELDS.contains(k)) {
                    fields.put(k, v);
                }
            });
            String profileState = null;
            try {
                Map<String, String> info = sipService.profileDetail(node, gw.profile());
                profileState = info.getOrDefault("state", "运行中");
            } catch (BizException e) {
                profileState = "不可用：" + e.getMessage();
                findings.add(new Finding("FAIL", "所属 Profile " + gw.profile() + " 不可用，网关无法工作"));
            }
            String overall = assess(gw, events, findings);
            return new GatewayDiagnosis(node.id(), node.name(), gw.profile(), name, Instant.now(), true, gw.state(),
                    gw.status(), overall, fields, profileState, events, findings);
        }
    }

    private static String assess(SipService.GatewayRow gw, List<GatewayStateEvent> events, List<Finding> findings) {
        String state = gw.state() == null ? "" : gw.state();
        String overall = "OK";
        switch (state) {
            case "REGED" -> findings.add(new Finding("OK", "已注册（REGED）"));
            case "NOREG" -> findings.add(new Finding("INFO", "NOREG：该网关配置为不注册（register=false），属于正常状态"));
            case "TRYING", "REGISTER", "UNREGISTER", "UNREGED" -> {
                findings.add(new Finding("WARN", "注册过程中或未注册（" + state + "），请稍后刷新确认"));
                overall = "WARN";
            }
            default -> {
                if (GatewayHealth.abnormal(Map.of("state", state, "status", gw.status() == null ? "" : gw.status()))) {
                    findings.add(new Finding("FAIL", "注册状态异常：" + state));
                    overall = "FAIL";
                } else {
                    findings.add(new Finding("INFO", "当前状态：" + state));
                }
            }
        }
        if ("DOWN".equalsIgnoreCase(gw.status())) {
            findings.add(new Finding("FAIL", "Ping 状态为 DOWN：对端不可达或未响应 OPTIONS"));
            overall = "FAIL";
        }
        events.stream().filter(e -> StringUtils.hasText(e.status()) && !e.status().startsWith("2")).findFirst()
                .ifPresent(e -> findings.add(new Finding("WARN", "最近一次失败响应：" + e.status()
                        + (e.phrase() == null ? "" : " " + e.phrase()) + "（" + e.at() + "，状态 " + e.state() + "）")));
        if (events.isEmpty()) {
            findings.add(new Finding("INFO", "平台运行以来未收到该网关的状态变化事件"));
        }
        findings.add(new Finding("INFO", "可在实时日志中按网关名称过滤查看相关日志"));
        return overall;
    }
}
