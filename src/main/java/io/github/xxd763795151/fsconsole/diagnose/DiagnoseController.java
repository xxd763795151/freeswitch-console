package io.github.xxd763795151.fsconsole.diagnose;

import io.github.xxd763795151.fsconsole.common.Result;
import io.github.xxd763795151.fsconsole.node.service.NodeAccessService;
import io.github.xxd763795151.fsconsole.security.SecurityUtils;
import io.github.xxd763795151.fsconsole.task.OpsTaskService;
import io.github.xxd763795151.fsconsole.task.OpsType;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * 运维诊断工具。健康检查作为单节点任务执行并记录在任务中心，前端轮询任务结果；
 * 通话诊断与网关诊断同步返回。所有诊断只执行只读命令，并受单节点诊断并发限制。
 */
@RestController
@RequestMapping("/api/diagnose")
public class DiagnoseController {

    private final OpsTaskService tasks;
    private final CallDiagnoseService callDiagnose;
    private final GatewayDiagnoseService gatewayDiagnose;
    private final NodeAccessService access;

    public DiagnoseController(OpsTaskService tasks, CallDiagnoseService callDiagnose,
                              GatewayDiagnoseService gatewayDiagnose, NodeAccessService access) {
        this.tasks = tasks;
        this.callDiagnose = callDiagnose;
        this.gatewayDiagnose = gatewayDiagnose;
        this.access = access;
    }

    @PostMapping("/health")
    @PreAuthorize("hasAuthority('diagnose:run')")
    public Result<OpsTaskService.TaskView> health(@RequestBody HealthBody body) {
        return Result.ok(tasks.create(SecurityUtils.currentUser(), List.of(access.check(body.nodeId())),
                new OpsTaskService.CreateRequest(OpsType.HEALTH_CHECK, null, body.requestId(), false, 1, false)));
    }

    /** 已采集事件需要 trace:view，缺少时只返回事件数量说明。 */
    @GetMapping("/call")
    @PreAuthorize("hasAuthority('diagnose:run') and hasAuthority('call:view')")
    public Result<CallDiagnoseService.CallDiagnosis> call(@RequestParam long nodeId, @RequestParam String uuid) {
        return Result.ok(callDiagnose.diagnose(access.check(nodeId), uuid, SecurityUtils.hasPermission("trace:view")));
    }

    @GetMapping("/gateway")
    @PreAuthorize("hasAuthority('diagnose:run') and hasAuthority('gateway:view')")
    public Result<GatewayDiagnoseService.GatewayDiagnosis> gateway(@RequestParam long nodeId,
                                                                   @RequestParam(required = false) String profile,
                                                                   @RequestParam String name) {
        return Result.ok(gatewayDiagnose.diagnose(access.check(nodeId), profile, name));
    }

    public record HealthBody(Long nodeId, String requestId) {
    }
}
