package io.github.xxd763795151.fsconsole.system.role;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.node.mapper.NodeGroupMapper;
import io.github.xxd763795151.fsconsole.security.SessionService;
import io.github.xxd763795151.fsconsole.system.audit.AuditContext;
import io.github.xxd763795151.fsconsole.system.audit.Audited;
import io.github.xxd763795151.fsconsole.system.user.UserRoleEntity;
import io.github.xxd763795151.fsconsole.system.user.UserRoleMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
public class RoleService {

    private static final Pattern CODE = Pattern.compile("^[A-Z][A-Z0-9_]{1,63}$");
    private static final String SUPER_ADMIN = "SUPER_ADMIN";

    private final RoleMapper roleMapper;
    private final PermissionMapper permissionMapper;
    private final RolePermissionMapper rolePermissionMapper;
    private final RoleNodeGroupMapper roleNodeGroupMapper;
    private final UserRoleMapper userRoleMapper;
    private final NodeGroupMapper nodeGroupMapper;
    private final SessionService sessionService;

    public RoleService(RoleMapper roleMapper, PermissionMapper permissionMapper,
                       RolePermissionMapper rolePermissionMapper, RoleNodeGroupMapper roleNodeGroupMapper,
                       UserRoleMapper userRoleMapper, NodeGroupMapper nodeGroupMapper, SessionService sessionService) {
        this.roleMapper = roleMapper;
        this.permissionMapper = permissionMapper;
        this.rolePermissionMapper = rolePermissionMapper;
        this.roleNodeGroupMapper = roleNodeGroupMapper;
        this.userRoleMapper = userRoleMapper;
        this.nodeGroupMapper = nodeGroupMapper;
        this.sessionService = sessionService;
    }

    public List<PermissionEntity> permissions() {
        return permissionMapper.selectList(Wrappers.<PermissionEntity>lambdaQuery().orderByAsc(PermissionEntity::getSort));
    }

    public List<RoleView> list() {
        Map<Long, String> permCodes = permissionMapper.selectList(null).stream()
                .collect(Collectors.toMap(PermissionEntity::getId, PermissionEntity::getCode));
        Map<Long, List<String>> rolePerms = rolePermissionMapper.selectList(null).stream()
                .collect(Collectors.groupingBy(RolePermissionEntity::getRoleId,
                        Collectors.mapping(rp -> permCodes.get(rp.getPermissionId()), Collectors.toList())));
        Map<Long, List<Long>> roleGroups = roleNodeGroupMapper.selectList(null).stream()
                .collect(Collectors.groupingBy(RoleNodeGroupEntity::getRoleId,
                        Collectors.mapping(RoleNodeGroupEntity::getGroupId, Collectors.toList())));
        Map<Long, Long> userCounts = userRoleMapper.selectList(null).stream()
                .collect(Collectors.groupingBy(UserRoleEntity::getRoleId, Collectors.counting()));
        return roleMapper.selectList(null).stream()
                .sorted(Comparator.comparing(RoleEntity::getId))
                .map(r -> new RoleView(r.getId(), r.getCode(), r.getName(), r.getDescription(),
                        Boolean.TRUE.equals(r.getBuiltin()), Boolean.TRUE.equals(r.getAllNodes()),
                        rolePerms.getOrDefault(r.getId(), List.of()).stream().sorted().toList(),
                        roleGroups.getOrDefault(r.getId(), List.of()),
                        userCounts.getOrDefault(r.getId(), 0L)))
                .toList();
    }

    @Transactional
    @Audited(value = "ROLE_CREATE", target = "#req.code()")
    public Long create(RoleRequest req) {
        if (req.code() == null || !CODE.matcher(req.code()).matches()) {
            throw BizException.badRequest("角色编码须为大写字母开头，仅含大写字母、数字和下划线");
        }
        if (roleMapper.selectCount(Wrappers.<RoleEntity>lambdaQuery().eq(RoleEntity::getCode, req.code())) > 0) {
            throw BizException.conflict("角色编码已存在");
        }
        RoleEntity role = new RoleEntity();
        role.setCode(req.code());
        role.setName(requireName(req.name()));
        role.setDescription(req.description());
        role.setBuiltin(false);
        role.setAllNodes(req.allNodes() == null || req.allNodes());
        role.setCreatedAt(LocalDateTime.now());
        roleMapper.insert(role);
        savePermissions(role.getId(), req.permissions());
        saveGroups(role.getId(), role.getAllNodes(), req.groupIds());
        AuditContext.detail("permissions=" + req.permissions() + ", allNodes=" + role.getAllNodes()
                + ", groups=" + req.groupIds());
        return role.getId();
    }

    @Transactional
    @Audited(value = "ROLE_UPDATE", target = "#id")
    public void update(Long id, RoleRequest req) {
        RoleEntity role = require(id);
        if (SUPER_ADMIN.equals(role.getCode())) {
            throw BizException.badRequest("超级管理员角色不可修改");
        }
        role.setName(requireName(req.name()));
        role.setDescription(req.description());
        if (req.allNodes() != null) {
            role.setAllNodes(req.allNodes());
        }
        roleMapper.updateById(role);
        rolePermissionMapper.delete(Wrappers.<RolePermissionEntity>lambdaQuery().eq(RolePermissionEntity::getRoleId, id));
        savePermissions(id, req.permissions());
        roleNodeGroupMapper.delete(Wrappers.<RoleNodeGroupEntity>lambdaQuery().eq(RoleNodeGroupEntity::getRoleId, id));
        saveGroups(id, role.getAllNodes(), req.groupIds());
        AuditContext.target(role.getCode());
        AuditContext.detail("permissions=" + req.permissions() + ", allNodes=" + role.getAllNodes()
                + ", groups=" + req.groupIds());
        expireRoleUsers(id);
    }

    @Transactional
    @Audited(value = "ROLE_DELETE", target = "#id")
    public void delete(Long id) {
        RoleEntity role = require(id);
        if (Boolean.TRUE.equals(role.getBuiltin())) {
            throw BizException.badRequest("内置角色不可删除");
        }
        if (userRoleMapper.selectCount(Wrappers.<UserRoleEntity>lambdaQuery().eq(UserRoleEntity::getRoleId, id)) > 0) {
            throw BizException.badRequest("角色仍有关联用户，不能删除");
        }
        AuditContext.target(role.getCode());
        rolePermissionMapper.delete(Wrappers.<RolePermissionEntity>lambdaQuery().eq(RolePermissionEntity::getRoleId, id));
        roleNodeGroupMapper.delete(Wrappers.<RoleNodeGroupEntity>lambdaQuery().eq(RoleNodeGroupEntity::getRoleId, id));
        roleMapper.deleteById(id);
    }

    /** 节点分组删除时清理角色关联，并让相关用户重新登录以刷新节点范围。 */
    public void onGroupDeleted(Long groupId) {
        List<Long> roleIds = roleNodeGroupMapper.selectList(Wrappers.<RoleNodeGroupEntity>lambdaQuery()
                .eq(RoleNodeGroupEntity::getGroupId, groupId)).stream().map(RoleNodeGroupEntity::getRoleId).toList();
        roleNodeGroupMapper.delete(Wrappers.<RoleNodeGroupEntity>lambdaQuery().eq(RoleNodeGroupEntity::getGroupId, groupId));
        roleIds.forEach(this::expireRoleUsers);
    }

    private void expireRoleUsers(Long roleId) {
        List<Long> userIds = userRoleMapper.selectList(Wrappers.<UserRoleEntity>lambdaQuery()
                .eq(UserRoleEntity::getRoleId, roleId)).stream().map(UserRoleEntity::getUserId).toList();
        sessionService.expireUsers(userIds);
    }

    private RoleEntity require(Long id) {
        RoleEntity role = roleMapper.selectById(id);
        if (role == null) {
            throw BizException.notFound("角色不存在");
        }
        return role;
    }

    private static String requireName(String name) {
        if (name == null || name.isBlank() || name.length() > 64) {
            throw BizException.badRequest("角色名称不能为空且不超过 64 个字符");
        }
        return name.trim();
    }

    private void savePermissions(Long roleId, List<String> codes) {
        if (codes == null || codes.isEmpty()) {
            return;
        }
        Map<String, Long> ids = permissionMapper.selectList(null).stream()
                .collect(Collectors.toMap(PermissionEntity::getCode, PermissionEntity::getId, (a, b) -> a));
        for (String code : codes.stream().distinct().toList()) {
            Long permId = ids.get(code);
            if (permId == null) {
                throw BizException.badRequest("未知权限: " + code);
            }
            rolePermissionMapper.insert(new RolePermissionEntity(roleId, permId));
        }
    }

    private void saveGroups(Long roleId, Boolean allNodes, List<Long> groupIds) {
        if (Boolean.TRUE.equals(allNodes) || groupIds == null || groupIds.isEmpty()) {
            return;
        }
        List<Long> distinct = groupIds.stream().distinct().toList();
        Map<Long, ?> existing = nodeGroupMapper.selectByIds(distinct).stream()
                .collect(Collectors.toMap(g -> g.getId(), Function.identity()));
        for (Long groupId : distinct) {
            if (!existing.containsKey(groupId)) {
                throw BizException.badRequest("节点分组不存在: " + groupId);
            }
            roleNodeGroupMapper.insert(new RoleNodeGroupEntity(roleId, groupId));
        }
    }

    public record RoleRequest(String code, String name, String description, Boolean allNodes,
                              List<String> permissions, List<Long> groupIds) {
    }

    public record RoleView(Long id, String code, String name, String description, boolean builtin,
                           boolean allNodes, List<String> permissions, List<Long> groupIds, long userCount) {
    }
}
