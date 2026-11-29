package io.github.xxd763795151.fsconsole.task;

import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.PageResult;
import io.github.xxd763795151.fsconsole.common.Result;
import io.github.xxd763795151.fsconsole.node.dto.NodeInfo;
import io.github.xxd763795151.fsconsole.node.service.NodeAccessService;
import io.github.xxd763795151.fsconsole.security.LoginUser;
import io.github.xxd763795151.fsconsole.security.SecurityUtils;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;

/**
 * 运维任务中心：批量任务的创建、查询、取消。目标节点逐个校验节点范围；
 * 查询只返回涉及授权节点的任务，且不展示范围外节点的执行结果。
 */
@RestController
@RequestMapping("/api/tasks")
public class OpsTaskController {

    private final OpsTaskService service;
    private final NodeAccessService access;

    public OpsTaskController(OpsTaskService service, NodeAccessService access) {
        this.service = service;
        this.access = access;
    }

    @GetMapping("/ops")
    @PreAuthorize("hasAuthority('task:view') or hasAuthority('task:execute')")
    public Result<List<OpsTaskService.OpTypeView>> types() {
        return Result.ok(service.types());
    }

    @PostMapping
    @PreAuthorize("hasAuthority('task:execute')")
    public Result<OpsTaskService.TaskView> create(@RequestBody CreateBody body) {
        List<NodeInfo> targets;
        if (body.nodeIds() != null && !body.nodeIds().isEmpty()) {
            targets = new ArrayList<>();
            for (Long id : new LinkedHashSet<>(body.nodeIds())) {
                targets.add(access.check(id));
            }
        } else if (body.groupId() != null) {
            targets = access.resolveScope(null, body.groupId());
        } else {
            throw BizException.badRequest("请选择目标节点或节点分组");
        }
        return Result.ok(service.create(SecurityUtils.currentUser(), targets, new OpsTaskService.CreateRequest(
                body.op(), body.command(), body.requestId(), body.stopOnFailure(), body.maxConcurrency(), body.confirmed())));
    }

    @GetMapping
    @PreAuthorize("hasAuthority('task:view')")
    public Result<PageResult<OpsTaskService.TaskView>> list(@RequestParam(defaultValue = "1") long page,
                                                            @RequestParam(defaultValue = "20") long size,
                                                            @RequestParam(required = false) String status,
                                                            @RequestParam(required = false) String op,
                                                            @RequestParam(defaultValue = "false") boolean mine) {
        LoginUser me = SecurityUtils.currentUser();
        return Result.ok(service.list(me, new OpsTaskService.TaskQuery(page, size, status, op, mine),
                access.accessibleNodeIds(me)));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('task:view')")
    public Result<OpsTaskService.TaskDetail> detail(@PathVariable long id) {
        LoginUser me = SecurityUtils.currentUser();
        return Result.ok(service.detail(me, id, access.accessibleNodeIds(me)));
    }

    @GetMapping("/{id}/items/{itemId}")
    @PreAuthorize("hasAuthority('task:view')")
    public Result<OpsTaskService.ItemDetail> item(@PathVariable long id, @PathVariable long itemId) {
        LoginUser me = SecurityUtils.currentUser();
        return Result.ok(service.item(me, id, itemId, access.accessibleNodeIds(me)));
    }

    @PostMapping("/{id}/cancel")
    @PreAuthorize("hasAuthority('task:execute')")
    public Result<OpsTaskService.TaskView> cancel(@PathVariable long id) {
        LoginUser me = SecurityUtils.currentUser();
        return Result.ok(service.cancel(me, id, access.accessibleNodeIds(me)));
    }

    public record CreateBody(OpsType op, List<Long> nodeIds, Long groupId, String command, String requestId,
                             Boolean stopOnFailure, Integer maxConcurrency, boolean confirmed) {
    }
}
