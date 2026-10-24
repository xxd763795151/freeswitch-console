package io.github.xxd763795151.fsconsole.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.MediaType;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

/**
 * 首次登录或密码被重置的用户，修改密码前只允许访问 /api/auth/**。
 * 由 SecurityConfig 加入安全过滤链，不注册为独立 Servlet Filter。
 */
public class MustChangePasswordFilter extends OncePerRequestFilter {

    @Override
    protected boolean shouldNotFilterAsyncDispatch() {
        return true;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String uri = request.getRequestURI();
        boolean guarded = uri.startsWith("/api/") && !uri.startsWith("/api/auth/") || uri.startsWith("/ws");
        if (guarded && SecurityUtils.currentUserOptional().map(LoginUser::isMustChangePassword).orElse(false)) {
            response.setStatus(403);
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            response.setCharacterEncoding(StandardCharsets.UTF_8.name());
            response.getWriter().write("{\"code\":4031,\"message\":\"请先修改初始密码\",\"data\":null}");
            return;
        }
        chain.doFilter(request, response);
    }
}
