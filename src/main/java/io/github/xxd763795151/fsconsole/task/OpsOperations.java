package io.github.xxd763795151.fsconsole.task;

import io.github.xxd763795151.fsconsole.collector.CollectorScheduler;
import io.github.xxd763795151.fsconsole.collector.NodeRuntimeCache;
import io.github.xxd763795151.fsconsole.collector.RuntimeSnapshot;
import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.diagnose.HealthCheckService;
import io.github.xxd763795151.fsconsole.esl.CommandRequest;
import io.github.xxd763795151.fsconsole.esl.CommandResult;
import io.github.xxd763795151.fsconsole.esl.EslCommandGateway;
import io.github.xxd763795151.fsconsole.esl.RiskLevel;
import io.github.xxd763795151.fsconsole.esl.parser.ModuleParser;
import io.github.xxd763795151.fsconsole.esl.parser.StatusInfo;
import io.github.xxd763795151.fsconsole.esl.parser.StatusParser;
import io.github.xxd763795151.fsconsole.node.dto.NodeInfo;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/**
 * 在单个节点上执行一种批量操作。命令一律经调度中心以采集优先级下发（不抢占交互请求），
 * 受节点队列、并发与超时限制；返回结果由执行器统一脱敏与截断后保存。
 */
@Component
public class OpsOperations {

    private final EslCommandGateway gateway;
    private final HealthCheckService healthCheck;
    private final CollectorScheduler collector;
    private final NodeRuntimeCache runtimeCache;
    private final JsonMapper json;

    public OpsOperations(EslCommandGateway gateway, HealthCheckService healthCheck, CollectorScheduler collector,
                         NodeRuntimeCache runtimeCache, JsonMapper json) {
        this.gateway = gateway;
        this.healthCheck = healthCheck;
        this.collector = collector;
        this.runtimeCache = runtimeCache;
        this.json = json;
    }

    /**
     * @param command COMMAND 类任务的命令（已通过授权）
     * @param heavy   是否按重查询限流
     */
    public record Spec(OpsType type, String command, RiskLevel risk, boolean heavy) {
    }

    /**
     * @param resultType TEXT / JSON
     */
    public record Outcome(boolean ok, String summary, String text, String resultType, int commandCount) {
    }

    public Outcome run(Spec spec, NodeInfo node, Duration timeout) {
        return switch (spec.type()) {
            case STATUS -> {
                CommandResult r = exec(node, "status", false, timeout);
                StatusInfo s = StatusParser.parse(r.body());
                String summary = r.ok() ? "版本 " + nvl(s.version()) + "；会话 " + nvl(s.sessions()) + " / " + nvl(s.maxSessions())
                        + "；SPS " + nvl(s.sps()) + " / " + nvl(s.spsMax()) + "；运行 " + nvl(s.uptimeSeconds()) + " 秒" : r.text();
                yield new Outcome(r.ok(), summary, r.body(), "TEXT", 1);
            }
            case VERSION -> {
                CommandResult r = exec(node, "version", false, timeout);
                yield new Outcome(r.ok(), r.text(), r.body(), "TEXT", 1);
            }
            case MODULES -> {
                CommandResult r = exec(node, "show modules as json", true, timeout);
                if (!r.ok() || r.truncated()) {
                    yield new Outcome(false, r.truncated() ? "模块列表结果被截断" : r.text(), r.body(), "TEXT", 1);
                }
                var modules = ModuleParser.parse(r.body()).stream().map(ModuleParser.ModuleInfo::name).toList();
                yield new Outcome(true, modules.size() + " 个模块", String.join("\n", modules), "TEXT", 1);
            }
            case SOFIA_STATUS -> {
                CommandResult r = exec(node, "sofia status", false, timeout);
                long running = r.body().lines().filter(l -> l.contains("RUNNING")).count();
                yield new Outcome(r.ok(), r.ok() ? running + " 个 Profile 运行中" : r.text(), r.body(), "TEXT", 1);
            }
            case COMMAND, RELOADXML -> {
                String cmd = spec.type() == OpsType.RELOADXML ? "reloadxml" : spec.command();
                CommandResult r = exec(node, cmd, spec.heavy(), timeout);
                if (spec.risk().requiresConfirm()) {
                    gateway.invalidate(node.id());
                }
                boolean ok = r.ok() && (spec.type() != OpsType.RELOADXML || r.text().contains("+OK"));
                String first = r.text().lines().findFirst().orElse("");
                yield new Outcome(ok, first.isEmpty() ? (ok ? "+OK" : "无输出") : first, r.body(), "TEXT", 1);
            }
            case HEALTH_CHECK -> {
                HealthCheckService.HealthReport report = healthCheck.check(node);
                yield new Outcome(report.overall() != HealthCheckService.CheckResult.FAIL,
                        label(report.overall()) + "：" + report.summary(), json.writeValueAsString(report), "JSON",
                        report.commandCount());
            }
            case REFRESH -> {
                try {
                    collector.refreshNow(node.id(), CollectorScheduler.Task.STATUS, CollectorScheduler.Task.COUNT,
                            CollectorScheduler.Task.SOFIA, CollectorScheduler.Task.GATEWAY)
                            .get(timeout.toMillis(), TimeUnit.MILLISECONDS);
                } catch (TimeoutException e) {
                    throw new BizException(HttpStatus.GATEWAY_TIMEOUT, "刷新等待超时：本地已停止等待，采集可能仍在进行");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new BizException(HttpStatus.SERVICE_UNAVAILABLE, "刷新被中断");
                } catch (ExecutionException e) {
                    if (e.getCause() instanceof BizException biz) {
                        throw biz;
                    }
                    throw new BizException(HttpStatus.BAD_GATEWAY, "刷新失败: " + e.getCause().getMessage());
                }
                RuntimeSnapshot s = runtimeCache.snapshot(node.id());
                String summary = "Channel " + nvl(s.channels()) + "，Call " + nvl(s.calls()) + "，Profile "
                        + (s.profiles() == null ? "-" : s.profiles().size()) + "，网关异常 " + s.gatewayAbnormal() + " / " + s.gatewayTotal();
                yield new Outcome(true, summary, null, "TEXT", 5);
            }
        };
    }

    private CommandResult exec(NodeInfo node, String command, boolean heavy, Duration timeout) {
        CommandRequest.Builder b = CommandRequest.api(node.id(), command).collect().timeout(timeout);
        if (heavy) {
            b.heavy();
        }
        return gateway.executeSync(b.build());
    }

    private static String label(HealthCheckService.CheckResult r) {
        return switch (r) {
            case PASS -> "正常";
            case WARN -> "警告";
            case FAIL -> "异常";
            default -> r.name();
        };
    }

    private static String nvl(Object v) {
        return v == null ? "-" : String.valueOf(v);
    }
}
