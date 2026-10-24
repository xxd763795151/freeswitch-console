package io.github.xxd763795151.fsconsole.node.service;

import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.node.dto.NodeInfo;
import io.github.xxd763795151.fsconsole.security.LoginUser;
import io.github.xxd763795151.fsconsole.security.SecurityUtils;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 节点范围授权。所有带节点参数的接口必须经过这里，不能仅依赖前端过滤。
 */
@Service
public class NodeAccessService {

    private final NodeDirectory directory;

    public NodeAccessService(NodeDirectory directory) {
        this.directory = directory;
    }

    /** null 表示可访问全部节点。 */
    public Set<Long> accessibleNodeIds(LoginUser user) {
        if (user.isAllNodes()) {
            return null;
        }
        Set<Long> ids = new HashSet<>();
        for (Long groupId : user.getGroupIds()) {
            ids.addAll(directory.nodeIdsInGroup(groupId));
        }
        return ids;
    }

    public boolean canAccess(LoginUser user, long nodeId) {
        Set<Long> ids = accessibleNodeIds(user);
        return ids == null || ids.contains(nodeId);
    }

    /** 校验当前用户可访问该节点，并返回节点信息。 */
    public NodeInfo check(Long nodeId) {
        if (nodeId == null) {
            throw BizException.badRequest("必须指定节点");
        }
        NodeInfo node = directory.find(nodeId).orElseThrow(() -> BizException.notFound("节点不存在"));
        if (!canAccess(SecurityUtils.currentUser(), nodeId)) {
            throw BizException.forbidden("无权访问该节点");
        }
        return node;
    }

    /**
     * 解析查询范围：指定节点 / 指定分组 / 全部，结果限定在当前用户的授权范围内。
     */
    public List<NodeInfo> resolveScope(Long nodeId, Long groupId) {
        if (nodeId != null) {
            return List.of(check(nodeId));
        }
        Set<Long> accessible = accessibleNodeIds(SecurityUtils.currentUser());
        List<NodeInfo> candidates = groupId != null ? directory.byIds(directory.nodeIdsInGroup(groupId)) : directory.all();
        return candidates.stream().filter(n -> accessible == null || accessible.contains(n.id())).toList();
    }
}
