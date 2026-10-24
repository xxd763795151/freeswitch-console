package io.github.xxd763795151.fsconsole.system.user;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.PageResult;
import io.github.xxd763795151.fsconsole.security.SecurityUtils;
import io.github.xxd763795151.fsconsole.security.SessionService;
import io.github.xxd763795151.fsconsole.system.audit.AuditContext;
import io.github.xxd763795151.fsconsole.system.audit.Audited;
import io.github.xxd763795151.fsconsole.system.role.RoleEntity;
import io.github.xxd763795151.fsconsole.system.role.RoleMapper;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

@Service
public class UserService {

    private static final Pattern USERNAME = Pattern.compile("^[A-Za-z0-9_.\\-]{3,64}$");

    private final UserMapper userMapper;
    private final UserRoleMapper userRoleMapper;
    private final RoleMapper roleMapper;
    private final PasswordEncoder encoder;
    private final SessionService sessionService;

    public UserService(UserMapper userMapper, UserRoleMapper userRoleMapper, RoleMapper roleMapper,
                       PasswordEncoder encoder, SessionService sessionService) {
        this.userMapper = userMapper;
        this.userRoleMapper = userRoleMapper;
        this.roleMapper = roleMapper;
        this.encoder = encoder;
        this.sessionService = sessionService;
    }

    public PageResult<UserView> page(long page, long size, String keyword) {
        Page<UserEntity> result = userMapper.selectPage(Page.of(page, size), Wrappers.<UserEntity>lambdaQuery()
                .and(StringUtils.hasText(keyword), w -> w.like(UserEntity::getUsername, keyword)
                        .or().like(UserEntity::getDisplayName, keyword))
                .orderByAsc(UserEntity::getId));
        List<Long> ids = result.getRecords().stream().map(UserEntity::getId).toList();
        Map<Long, List<Long>> roleIds = ids.isEmpty() ? Map.of() : userRoleMapper.selectList(
                        Wrappers.<UserRoleEntity>lambdaQuery().in(UserRoleEntity::getUserId, ids)).stream()
                .collect(Collectors.groupingBy(UserRoleEntity::getUserId,
                        Collectors.mapping(UserRoleEntity::getRoleId, Collectors.toList())));
        return PageResult.of(result, u -> UserView.of(u, roleIds.getOrDefault(u.getId(), List.of())));
    }

    @Transactional
    @Audited(value = "USER_CREATE", target = "#req.username()")
    public Long create(UserRequest req) {
        if (req.username() == null || !USERNAME.matcher(req.username()).matches()) {
            throw BizException.badRequest("用户名只能包含字母、数字、下划线、点和短横线，长度 3-64");
        }
        if (userMapper.selectCount(Wrappers.<UserEntity>lambdaQuery().eq(UserEntity::getUsername, req.username())) > 0) {
            throw BizException.conflict("用户名已存在");
        }
        checkPasswordPolicy(req.password());
        UserEntity user = new UserEntity();
        user.setUsername(req.username());
        user.setDisplayName(req.displayName());
        user.setPasswordHash(encoder.encode(req.password()));
        user.setEnabled(req.enabled() == null || req.enabled());
        user.setMustChangePassword(true);
        user.setCreatedAt(LocalDateTime.now());
        user.setUpdatedAt(LocalDateTime.now());
        userMapper.insert(user);
        saveRoles(user.getId(), req.roleIds());
        AuditContext.detail("roles=" + req.roleIds());
        return user.getId();
    }

    @Transactional
    @Audited(value = "USER_UPDATE", target = "#id")
    public void update(Long id, UserRequest req) {
        UserEntity user = require(id);
        boolean self = id.equals(SecurityUtils.currentUser().getId());
        boolean disabling = req.enabled() != null && !req.enabled() && Boolean.TRUE.equals(user.getEnabled());
        if (self && disabling) {
            throw BizException.badRequest("不能禁用当前登录用户");
        }
        List<Long> before = roleIdsOf(id);
        if (req.roleIds() != null && isSuperAdmin(before) && !isSuperAdmin(req.roleIds())) {
            ensureAnotherSuperAdmin(id);
        }
        if (disabling && isSuperAdmin(before)) {
            ensureAnotherSuperAdmin(id);
        }
        user.setDisplayName(req.displayName());
        if (req.enabled() != null) {
            user.setEnabled(req.enabled());
        }
        user.setUpdatedAt(LocalDateTime.now());
        userMapper.updateById(user);
        boolean rolesChanged = false;
        if (req.roleIds() != null && !before.stream().sorted().toList().equals(req.roleIds().stream().sorted().toList())) {
            userRoleMapper.delete(Wrappers.<UserRoleEntity>lambdaQuery().eq(UserRoleEntity::getUserId, id));
            saveRoles(id, req.roleIds());
            rolesChanged = true;
        }
        AuditContext.target(user.getUsername());
        AuditContext.detail("enabled=" + user.getEnabled() + ", roles=" + req.roleIds());
        if (disabling || rolesChanged) {
            sessionService.expireUser(id);
        }
    }

    @Transactional
    @Audited(value = "USER_RESET_PASSWORD", target = "#id")
    public void resetPassword(Long id, String newPassword) {
        UserEntity user = require(id);
        checkPasswordPolicy(newPassword);
        user.setPasswordHash(encoder.encode(newPassword));
        user.setMustChangePassword(true);
        user.setUpdatedAt(LocalDateTime.now());
        userMapper.updateById(user);
        AuditContext.target(user.getUsername());
        sessionService.expireUser(id);
    }

    @Transactional
    public void changeOwnPassword(Long id, String oldPassword, String newPassword) {
        UserEntity user = require(id);
        if (!encoder.matches(oldPassword, user.getPasswordHash())) {
            throw BizException.badRequest("原密码不正确");
        }
        if (oldPassword.equals(newPassword)) {
            throw BizException.badRequest("新密码不能与原密码相同");
        }
        checkPasswordPolicy(newPassword);
        user.setPasswordHash(encoder.encode(newPassword));
        user.setMustChangePassword(false);
        user.setUpdatedAt(LocalDateTime.now());
        userMapper.updateById(user);
    }

    public void markLogin(Long id, String ip) {
        UserEntity user = new UserEntity();
        user.setId(id);
        user.setLastLoginAt(LocalDateTime.now());
        user.setLastLoginIp(ip);
        userMapper.updateById(user);
    }

    private UserEntity require(Long id) {
        UserEntity user = userMapper.selectById(id);
        if (user == null) {
            throw BizException.notFound("用户不存在");
        }
        return user;
    }

    private List<Long> roleIdsOf(Long userId) {
        return userRoleMapper.selectList(Wrappers.<UserRoleEntity>lambdaQuery().eq(UserRoleEntity::getUserId, userId))
                .stream().map(UserRoleEntity::getRoleId).toList();
    }

    private void saveRoles(Long userId, List<Long> roleIds) {
        if (roleIds == null || roleIds.isEmpty()) {
            return;
        }
        if (roleMapper.selectByIds(roleIds).size() != roleIds.stream().distinct().count()) {
            throw BizException.badRequest("角色不存在");
        }
        roleIds.stream().distinct().forEach(roleId -> userRoleMapper.insert(new UserRoleEntity(userId, roleId)));
    }

    private boolean isSuperAdmin(List<Long> roleIds) {
        if (roleIds == null || roleIds.isEmpty()) {
            return false;
        }
        return roleMapper.selectByIds(roleIds).stream().anyMatch(r -> "SUPER_ADMIN".equals(r.getCode()));
    }

    private void ensureAnotherSuperAdmin(Long excludedUserId) {
        RoleEntity role = roleMapper.selectOne(Wrappers.<RoleEntity>lambdaQuery().eq(RoleEntity::getCode, "SUPER_ADMIN"));
        List<Long> others = userRoleMapper.selectList(Wrappers.<UserRoleEntity>lambdaQuery()
                        .eq(UserRoleEntity::getRoleId, role.getId()).ne(UserRoleEntity::getUserId, excludedUserId))
                .stream().map(UserRoleEntity::getUserId).toList();
        boolean hasEnabled = !others.isEmpty() && userMapper.selectByIds(others).stream()
                .anyMatch(u -> Boolean.TRUE.equals(u.getEnabled()));
        if (!hasEnabled) {
            throw BizException.badRequest("至少需要保留一个启用的超级管理员");
        }
    }

    static void checkPasswordPolicy(String password) {
        if (password == null || password.length() < 8 || password.length() > 64
                || !password.matches(".*[A-Za-z].*") || !password.matches(".*\\d.*")) {
            throw BizException.badRequest("密码长度 8-64 位，且必须同时包含字母和数字");
        }
    }

    public record UserRequest(String username, String displayName, String password, Boolean enabled,
                              List<Long> roleIds) {
    }

    public record UserView(Long id, String username, String displayName, boolean enabled,
                           boolean mustChangePassword, LocalDateTime lastLoginAt, String lastLoginIp,
                           LocalDateTime createdAt, List<Long> roleIds) {
        static UserView of(UserEntity u, List<Long> roleIds) {
            return new UserView(u.getId(), u.getUsername(), u.getDisplayName(), Boolean.TRUE.equals(u.getEnabled()),
                    Boolean.TRUE.equals(u.getMustChangePassword()), u.getLastLoginAt(), u.getLastLoginIp(),
                    u.getCreatedAt(), roleIds);
        }
    }
}
