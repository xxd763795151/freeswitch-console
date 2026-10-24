package io.github.xxd763795151.fsconsole.security;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import io.github.xxd763795151.fsconsole.config.FsConsoleProperties;
import io.github.xxd763795151.fsconsole.system.role.RoleEntity;
import io.github.xxd763795151.fsconsole.system.role.RoleMapper;
import io.github.xxd763795151.fsconsole.system.user.UserEntity;
import io.github.xxd763795151.fsconsole.system.user.UserMapper;
import io.github.xxd763795151.fsconsole.system.user.UserRoleEntity;
import io.github.xxd763795151.fsconsole.system.user.UserRoleMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.ApplicationArguments;
import org.springframework.boot.ApplicationRunner;
import org.springframework.core.annotation.Order;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.security.SecureRandom;
import java.time.LocalDateTime;

/**
 * 首次启动时创建超级管理员 admin。初始密码优先取配置，否则随机生成并在日志中打印一次；首次登录强制修改密码。
 */
@Component
@Order(0)
public class AdminInitializer implements ApplicationRunner {

    private static final Logger log = LoggerFactory.getLogger(AdminInitializer.class);
    private static final String CHARS = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789";

    private final UserMapper userMapper;
    private final RoleMapper roleMapper;
    private final UserRoleMapper userRoleMapper;
    private final PasswordEncoder encoder;
    private final FsConsoleProperties properties;

    public AdminInitializer(UserMapper userMapper, RoleMapper roleMapper, UserRoleMapper userRoleMapper,
                            PasswordEncoder encoder, FsConsoleProperties properties) {
        this.userMapper = userMapper;
        this.roleMapper = roleMapper;
        this.userRoleMapper = userRoleMapper;
        this.encoder = encoder;
        this.properties = properties;
    }

    @Override
    @Transactional
    public void run(ApplicationArguments args) {
        if (userMapper.selectCount(null) > 0) {
            return;
        }
        String configured = properties.security() == null ? null : properties.security().initAdminPassword();
        boolean generated = configured == null || configured.isBlank();
        String password = generated ? randomPassword() : configured;

        UserEntity admin = new UserEntity();
        admin.setUsername("admin");
        admin.setDisplayName("超级管理员");
        admin.setPasswordHash(encoder.encode(password));
        admin.setEnabled(true);
        admin.setMustChangePassword(true);
        admin.setCreatedAt(LocalDateTime.now());
        admin.setUpdatedAt(LocalDateTime.now());
        userMapper.insert(admin);
        RoleEntity role = roleMapper.selectOne(Wrappers.<RoleEntity>lambdaQuery().eq(RoleEntity::getCode, "SUPER_ADMIN"));
        userRoleMapper.insert(new UserRoleEntity(admin.getId(), role.getId()));

        if (generated) {
            log.warn("""

                    ================================================================
                      已创建初始管理员账号  用户名: admin  初始密码: {}
                      首次登录后必须修改密码。该密码不会再次显示。
                    ================================================================""", password);
        } else {
            log.warn("已使用配置的初始密码创建管理员账号 admin，首次登录后必须修改密码");
        }
    }

    private static String randomPassword() {
        SecureRandom random = new SecureRandom();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < 14; i++) {
            sb.append(CHARS.charAt(random.nextInt(CHARS.length())));
        }
        return sb.toString();
    }
}
