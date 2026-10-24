package io.github.xxd763795151.fsconsole.security;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import io.github.xxd763795151.fsconsole.system.role.PermissionMapper;
import io.github.xxd763795151.fsconsole.system.role.RoleEntity;
import io.github.xxd763795151.fsconsole.system.role.RoleMapper;
import io.github.xxd763795151.fsconsole.system.role.RoleNodeGroupEntity;
import io.github.xxd763795151.fsconsole.system.role.RoleNodeGroupMapper;
import io.github.xxd763795151.fsconsole.system.user.UserEntity;
import io.github.xxd763795151.fsconsole.system.user.UserMapper;
import io.github.xxd763795151.fsconsole.system.user.UserRoleEntity;
import io.github.xxd763795151.fsconsole.system.user.UserRoleMapper;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.stereotype.Service;

import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class UserDetailsServiceImpl implements UserDetailsService {

    private final UserMapper userMapper;
    private final UserRoleMapper userRoleMapper;
    private final RoleMapper roleMapper;
    private final PermissionMapper permissionMapper;
    private final RoleNodeGroupMapper roleNodeGroupMapper;

    public UserDetailsServiceImpl(UserMapper userMapper, UserRoleMapper userRoleMapper, RoleMapper roleMapper,
                                  PermissionMapper permissionMapper, RoleNodeGroupMapper roleNodeGroupMapper) {
        this.userMapper = userMapper;
        this.userRoleMapper = userRoleMapper;
        this.roleMapper = roleMapper;
        this.permissionMapper = permissionMapper;
        this.roleNodeGroupMapper = roleNodeGroupMapper;
    }

    @Override
    public LoginUser loadUserByUsername(String username) {
        UserEntity user = userMapper.selectOne(Wrappers.<UserEntity>lambdaQuery().eq(UserEntity::getUsername, username));
        if (user == null) {
            throw new UsernameNotFoundException("用户不存在");
        }
        return build(user);
    }

    public LoginUser build(UserEntity user) {
        List<Long> roleIds = userRoleMapper.selectList(
                        Wrappers.<UserRoleEntity>lambdaQuery().eq(UserRoleEntity::getUserId, user.getId()))
                .stream().map(UserRoleEntity::getRoleId).toList();
        Set<String> roleCodes = new HashSet<>();
        Set<String> permissions = new HashSet<>();
        Set<Long> groupIds = new HashSet<>();
        boolean allNodes = false;
        if (!roleIds.isEmpty()) {
            List<RoleEntity> roles = roleMapper.selectByIds(roleIds);
            roleCodes = roles.stream().map(RoleEntity::getCode).collect(Collectors.toSet());
            allNodes = roles.stream().anyMatch(r -> Boolean.TRUE.equals(r.getAllNodes()));
            permissions.addAll(permissionMapper.selectCodesByRoleIds(roleIds));
            if (!allNodes) {
                roleNodeGroupMapper.selectList(Wrappers.<RoleNodeGroupEntity>lambdaQuery()
                                .in(RoleNodeGroupEntity::getRoleId, roleIds))
                        .forEach(rel -> groupIds.add(rel.getGroupId()));
            }
        }
        return new LoginUser(user.getId(), user.getUsername(), user.getDisplayName(), user.getPasswordHash(),
                Boolean.TRUE.equals(user.getEnabled()), Boolean.TRUE.equals(user.getMustChangePassword()),
                roleCodes, permissions, allNodes, groupIds);
    }
}
