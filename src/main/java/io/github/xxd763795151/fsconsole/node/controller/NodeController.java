package io.github.xxd763795151.fsconsole.node.controller;

import io.github.xxd763795151.fsconsole.collector.CapabilityService;
import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.Result;
import io.github.xxd763795151.fsconsole.esl.ConnectionTester;
import io.github.xxd763795151.fsconsole.esl.NodeConnectionManager;
import io.github.xxd763795151.fsconsole.node.dto.NodeDetail;
import io.github.xxd763795151.fsconsole.node.dto.NodeRequest;
import io.github.xxd763795151.fsconsole.node.dto.NodeView;
import io.github.xxd763795151.fsconsole.node.dto.TestRequest;
import io.github.xxd763795151.fsconsole.node.entity.NodeConnLogEntity;
import io.github.xxd763795151.fsconsole.node.entity.NodeTagEntity;
import io.github.xxd763795151.fsconsole.node.service.NodeAccessService;
import io.github.xxd763795151.fsconsole.node.service.NodeDirectory;
import io.github.xxd763795151.fsconsole.node.service.NodeQueryService;
import io.github.xxd763795151.fsconsole.node.service.NodeService;
import io.github.xxd763795151.fsconsole.security.SecurityUtils;
import io.github.xxd763795151.fsconsole.system.audit.AuditService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.util.StringUtils;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api/nodes")
public class NodeController {

    private final NodeService nodeService;
    private final NodeQueryService queryService;
    private final NodeDirectory directory;
    private final NodeAccessService access;
    private final NodeConnectionManager connections;
    private final AuditService auditService;
    private final CapabilityService capabilities;

    public NodeController(NodeService nodeService, NodeQueryService queryService, NodeDirectory directory,
                          NodeAccessService access, NodeConnectionManager connections, AuditService auditService,
                          CapabilityService capabilities) {
        this.capabilities = capabilities;
        this.nodeService = nodeService;
        this.queryService = queryService;
        this.directory = directory;
        this.access = access;
        this.connections = connections;
        this.auditService = auditService;
    }

    /** 节点列表：配置 + 运行态缓存（不实时查询 FreeSWITCH）。 */
    @GetMapping
    @PreAuthorize("hasAuthority('node:view') or hasAuthority('dashboard:view')")
    public Result<List<NodeView>> list(@RequestParam(required = false) Long groupId,
                                       @RequestParam(required = false) String keyword,
                                       @RequestParam(required = false) String status,
                                       @RequestParam(required = false) String tag,
                                       @RequestParam(required = false, defaultValue = "id") String sort,
                                       @RequestParam(required = false, defaultValue = "asc") String order) {
        return Result.ok(queryService.list(access.resolveScope(null, groupId), keyword, status, tag, sort, order));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('node:view')")
    public Result<NodeDetail> detail(@PathVariable long id) {
        return Result.ok(queryService.detail(access.check(id), SecurityUtils.hasPermission("audit:view")));
    }

    /** 节点能力（支持 / 不支持 / 未知），来自连接后的只读探测。 */
    @GetMapping("/{id}/capabilities")
    @PreAuthorize("hasAuthority('node:view')")
    public Result<CapabilityService.CapabilityView> capabilities(@PathVariable long id) {
        return Result.ok(capabilities.view(access.check(id)));
    }

    /** 手动重新探测能力（只读命令，每节点每分钟最多一次）。 */
    @PostMapping("/{id}/capabilities/refresh")
    @PreAuthorize("hasAuthority('node:view')")
    public Result<CapabilityService.CapabilityView> refreshCapabilities(@PathVariable long id) {
        return Result.ok(capabilities.refresh(access.check(id)));
    }

    @GetMapping("/{id}/conn-logs")
    @PreAuthorize("hasAuthority('node:view')")
    public Result<List<NodeConnLogEntity>> connLogs(@PathVariable long id,
                                                    @RequestParam(defaultValue = "100") int limit) {
        access.check(id);
        return Result.ok(queryService.connLogs(id, limit));
    }

    @PostMapping
    @PreAuthorize("hasAuthority('node:create')")
    public Result<Long> create(@RequestBody NodeRequest body) {
        if (!SecurityUtils.currentUser().isAllNodes()) {
            throw BizException.forbidden("仅可访问全部节点的用户可以新增节点");
        }
        return Result.ok(nodeService.create(body));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('node:update')")
    public Result<Void> update(@PathVariable long id, @RequestBody NodeRequest body) {
        access.check(id);
        nodeService.update(id, body);
        return Result.ok();
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('node:delete')")
    public Result<Void> delete(@PathVariable long id) {
        access.check(id);
        nodeService.delete(id);
        return Result.ok();
    }

    /**
     * 连接测试。传 nodeId 且未填写密码时使用已保存的密码（密码不回传前端）。
     */
    @PostMapping("/test")
    @PreAuthorize("hasAuthority('node:create') or hasAuthority('node:update')")
    public Result<ConnectionTester.TestResult> test(@RequestBody TestRequest body) {
        // 使用已保存密码时，须有该节点的访问权限
        if (body.nodeId() != null && !StringUtils.hasLength(body.password())) {
            access.check(body.nodeId());
        }
        return Result.ok(nodeService.testConnection(body));
    }

    @PostMapping("/{id}/reconnect")
    @PreAuthorize("hasAuthority('node:connect')")
    public Result<Void> reconnect(@PathVariable long id) {
        access.check(id);
        long start = System.currentTimeMillis();
        connections.reconnect(id);
        auditService.record("NODE_RECONNECT", id, directory.nameOf(id), null, true, "已发起重连",
                System.currentTimeMillis() - start);
        return Result.ok();
    }

    @PostMapping("/{id}/disconnect")
    @PreAuthorize("hasAuthority('node:connect')")
    public Result<Void> disconnect(@PathVariable long id) {
        access.check(id);
        long start = System.currentTimeMillis();
        connections.disconnect(id);
        auditService.record("NODE_DISCONNECT", id, directory.nameOf(id), null, true, "已手动断开",
                System.currentTimeMillis() - start);
        return Result.ok();
    }

    @GetMapping("/tags")
    @PreAuthorize("hasAuthority('node:view')")
    public Result<List<NodeTagEntity>> tags() {
        return Result.ok(nodeService.tags());
    }
}
