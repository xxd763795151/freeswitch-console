package io.github.xxd763795151.fsconsole.security;

import io.github.xxd763795151.fsconsole.common.BizException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;

import java.util.Optional;

public final class SecurityUtils {

    private SecurityUtils() {
    }

    public static Optional<LoginUser> currentUserOptional() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof LoginUser user) {
            return Optional.of(user);
        }
        return Optional.empty();
    }

    public static LoginUser currentUser() {
        return currentUserOptional().orElseThrow(() -> new BizException(HttpStatus.UNAUTHORIZED, "未登录"));
    }

    public static boolean hasPermission(String code) {
        return currentUserOptional().map(u -> u.hasPermission(code)).orElse(false);
    }

    public static void requirePermission(String code) {
        if (!hasPermission(code)) {
            throw BizException.forbidden("缺少权限: " + code);
        }
    }
}
