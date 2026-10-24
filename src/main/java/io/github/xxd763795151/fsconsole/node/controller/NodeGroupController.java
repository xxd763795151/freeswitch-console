package io.github.xxd763795151.fsconsole.node.controller;

import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.Result;
import io.github.xxd763795151.fsconsole.node.dto.GroupRequest;
import io.github.xxd763795151.fsconsole.node.dto.GroupView;
import io.github.xxd763795151.fsconsole.node.service.NodeAccessService;
import io.github.xxd763795151.fsconsole.node.service.NodeGroupService;
import io.github.xxd763795151.fsconsole.security.LoginUser;
import io.github.xxd763795151.fsconsole.security.SecurityUtils;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Set;

@RestController
@RequestMapping("/api/node-groups")
public class NodeGroupController {

    private final NodeGroupService groupService;
    private final NodeAccessService access;

    public NodeGroupController(NodeGroupService groupService, NodeAccessService access) {
        this.groupService = groupService;
        this.access = access;
    }

    /** 分组列表；节点成员按当前用户的节点范围过滤。角色管理页面也需要完整分组列表。 */
    @GetMapping
    public Result<List<GroupView>> list() {
        LoginUser user = SecurityUtils.currentUser();
        Set<Long> accessible = access.accessibleNodeIds(user);
        boolean manage = user.hasPermission("role:manage") || user.hasPermission("group:manage");
        return Result.ok(groupService.list().stream()
                .filter(g -> manage || accessible == null || user.getGroupIds().contains(g.id()))
                .map(g -> accessible == null ? g : new GroupView(g.id(), g.name(), g.description(),
                        g.createdAt(), g.nodeIds().stream().filter(accessible::contains).toList()))
                .toList());
    }

    @PostMapping
    @PreAuthorize("hasAuthority('group:manage')")
    public Result<Long> create(@RequestBody GroupRequest body) {
        requireAllNodes();
        return Result.ok(groupService.create(body));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('group:manage')")
    public Result<Void> update(@PathVariable long id, @RequestBody GroupRequest body) {
        requireAllNodes();
        groupService.update(id, body);
        return Result.ok();
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('group:manage')")
    public Result<Void> delete(@PathVariable long id) {
        requireAllNodes();
        groupService.delete(id);
        return Result.ok();
    }

    /** 分组决定节点授权范围，只有可访问全部节点的用户才能维护分组，防止越权扩大范围。 */
    private static void requireAllNodes() {
        if (!SecurityUtils.currentUser().isAllNodes()) {
            throw BizException.forbidden("仅可访问全部节点的用户可以维护节点分组");
        }
    }
}
