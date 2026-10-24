package io.github.xxd763795151.fsconsole.security;

import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.Result;
import io.github.xxd763795151.fsconsole.node.service.NodeAccessService;
import io.github.xxd763795151.fsconsole.system.audit.AuditService;
import io.github.xxd763795151.fsconsole.system.user.UserService;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.AuthenticationManager;
import org.springframework.security.authentication.DisabledException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.AuthenticationException;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Set;

@RestController
@RequestMapping("/api/auth")
public class AuthController {

    private final AuthenticationManager authenticationManager;
    private final SecurityContextRepository contextRepository;
    private final SessionService sessionService;
    private final LoginAttemptLimiter limiter;
    private final UserService userService;
    private final AuditService auditService;
    private final NodeAccessService nodeAccessService;

    public AuthController(AuthenticationManager authenticationManager, SecurityContextRepository contextRepository,
                          SessionService sessionService, LoginAttemptLimiter limiter, UserService userService,
                          AuditService auditService, NodeAccessService nodeAccessService) {
        this.authenticationManager = authenticationManager;
        this.contextRepository = contextRepository;
        this.sessionService = sessionService;
        this.limiter = limiter;
        this.userService = userService;
        this.auditService = auditService;
        this.nodeAccessService = nodeAccessService;
    }

    /** 触发 CSRF Cookie 下发（XSRF-TOKEN），前端在登录前调用一次。 */
    @GetMapping("/csrf")
    public Result<String> csrf(CsrfToken token) {
        return Result.ok(token.getHeaderName());
    }

    @PostMapping("/login")
    public Result<MeView> login(@Valid @RequestBody LoginRequest body, HttpServletRequest request,
                                HttpServletResponse response) {
        String ip = request.getRemoteAddr();
        if (limiter.isLocked(body.username(), ip)) {
            throw new BizException(HttpStatus.TOO_MANY_REQUESTS, "登录失败次数过多，请 5 分钟后再试");
        }
        Authentication auth;
        try {
            auth = authenticationManager.authenticate(
                    UsernamePasswordAuthenticationToken.unauthenticated(body.username(), body.password()));
        } catch (DisabledException e) {
            auditService.recordAs(body.username(), "LOGIN", null, false, "用户已禁用");
            throw new BizException(HttpStatus.UNAUTHORIZED, "用户已禁用");
        } catch (AuthenticationException e) {
            limiter.onFailure(body.username(), ip);
            auditService.recordAs(body.username(), "LOGIN", null, false, "用户名或密码错误");
            throw new BizException(HttpStatus.UNAUTHORIZED, "用户名或密码错误");
        }
        limiter.onSuccess(body.username(), ip);
        // 防会话固定：登录成功后更换会话 ID
        request.getSession(true);
        request.changeSessionId();
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(auth);
        SecurityContextHolder.setContext(context);
        contextRepository.saveContext(context, request, response);
        LoginUser user = (LoginUser) auth.getPrincipal();
        sessionService.register(request.getSession().getId(), user);
        userService.markLogin(user.getId(), ip);
        auditService.record("LOGIN", null, user.getUsername(), null, true, "登录成功", 0);
        return Result.ok(me(user));
    }

    @GetMapping("/me")
    public Result<MeView> me() {
        return Result.ok(me(SecurityUtils.currentUser()));
    }

    @PostMapping("/password")
    public Result<Void> changePassword(@Valid @RequestBody ChangePasswordRequest body) {
        LoginUser user = SecurityUtils.currentUser();
        userService.changeOwnPassword(user.getId(), body.oldPassword(), body.newPassword());
        user.setMustChangePassword(false);
        auditService.record("PASSWORD_CHANGE", null, user.getUsername(), null, true, "修改密码成功", 0);
        return Result.ok();
    }

    private MeView me(LoginUser user) {
        Set<Long> nodeIds = nodeAccessService.accessibleNodeIds(user);
        return new MeView(user.getId(), user.getUsername(), user.getDisplayName(), user.isMustChangePassword(),
                user.getRoles().stream().sorted().toList(), user.getPermissions().stream().sorted().toList(),
                user.isAllNodes(), nodeIds == null ? null : nodeIds.stream().sorted().toList());
    }

    public record LoginRequest(@NotBlank @Size(max = 64) String username, @NotBlank @Size(max = 128) String password) {
    }

    public record ChangePasswordRequest(@NotBlank String oldPassword, @NotBlank @Size(min = 8, max = 64) String newPassword) {
    }

    /** nodeIds 为 null 表示可访问全部节点。 */
    public record MeView(Long id, String username, String displayName, boolean mustChangePassword,
                         List<String> roles, List<String> permissions, boolean allNodes, List<Long> nodeIds) {
    }
}
