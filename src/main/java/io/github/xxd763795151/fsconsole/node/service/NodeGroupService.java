package io.github.xxd763795151.fsconsole.node.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.node.dto.GroupRequest;
import io.github.xxd763795151.fsconsole.node.dto.GroupView;
import io.github.xxd763795151.fsconsole.node.entity.NodeGroupEntity;
import io.github.xxd763795151.fsconsole.node.entity.NodeGroupRelEntity;
import io.github.xxd763795151.fsconsole.node.mapper.NodeGroupMapper;
import io.github.xxd763795151.fsconsole.node.mapper.NodeGroupRelMapper;
import io.github.xxd763795151.fsconsole.system.audit.AuditContext;
import io.github.xxd763795151.fsconsole.system.audit.Audited;
import io.github.xxd763795151.fsconsole.system.role.RoleService;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

@Service
public class NodeGroupService {

    private final NodeGroupMapper groupMapper;
    private final NodeGroupRelMapper relMapper;
    private final NodeDirectory directory;
    private final RoleService roleService;

    public NodeGroupService(NodeGroupMapper groupMapper, NodeGroupRelMapper relMapper, NodeDirectory directory,
                            RoleService roleService) {
        this.groupMapper = groupMapper;
        this.relMapper = relMapper;
        this.directory = directory;
        this.roleService = roleService;
    }

    public List<GroupView> list() {
        return directory.groups().stream()
                .map(g -> new GroupView(g.getId(), g.getName(), g.getDescription(), g.getCreatedAt(),
                        directory.nodeIdsInGroup(g.getId())))
                .toList();
    }

    @Transactional
    @Audited(value = "GROUP_CREATE", target = "#req.name()")
    public long create(GroupRequest req) {
        validate(req, null);
        NodeGroupEntity group = new NodeGroupEntity();
        group.setName(req.name().trim());
        group.setDescription(req.description());
        group.setCreatedAt(LocalDateTime.now());
        groupMapper.insert(group);
        saveMembers(group.getId(), req.nodeIds());
        directory.reload();
        return group.getId();
    }

    @Transactional
    @Audited(value = "GROUP_UPDATE", target = "#req.name()")
    public void update(long id, GroupRequest req) {
        NodeGroupEntity group = require(id);
        validate(req, id);
        group.setName(req.name().trim());
        group.setDescription(req.description());
        groupMapper.updateById(group);
        if (req.nodeIds() != null) {
            relMapper.delete(Wrappers.<NodeGroupRelEntity>lambdaQuery().eq(NodeGroupRelEntity::getGroupId, id));
            saveMembers(id, req.nodeIds());
        }
        AuditContext.detail("nodes=" + req.nodeIds());
        directory.reload();
    }

    @Transactional
    @Audited(value = "GROUP_DELETE", target = "#id")
    public void delete(long id) {
        NodeGroupEntity group = require(id);
        AuditContext.target(group.getName());
        relMapper.delete(Wrappers.<NodeGroupRelEntity>lambdaQuery().eq(NodeGroupRelEntity::getGroupId, id));
        groupMapper.deleteById(id);
        roleService.onGroupDeleted(id);
        directory.reload();
    }

    private NodeGroupEntity require(long id) {
        NodeGroupEntity group = groupMapper.selectById(id);
        if (group == null) {
            throw BizException.notFound("分组不存在");
        }
        return group;
    }

    private void validate(GroupRequest req, Long excludeId) {
        if (req.name() == null || req.name().isBlank() || req.name().length() > 64) {
            throw BizException.badRequest("分组名称不能为空且不超过 64 个字符");
        }
        long count = groupMapper.selectCount(Wrappers.<NodeGroupEntity>lambdaQuery()
                .eq(NodeGroupEntity::getName, req.name().trim()).ne(excludeId != null, NodeGroupEntity::getId, excludeId));
        if (count > 0) {
            throw BizException.conflict("分组名称已存在");
        }
    }

    private void saveMembers(long groupId, List<Long> nodeIds) {
        if (nodeIds == null) {
            return;
        }
        for (Long nodeId : nodeIds.stream().distinct().toList()) {
            if (directory.find(nodeId).isEmpty()) {
                throw BizException.badRequest("节点不存在: " + nodeId);
            }
            relMapper.insert(new NodeGroupRelEntity(nodeId, groupId));
        }
    }
}
