package io.github.xxd763795151.fsconsole.sip;

import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.Result;
import io.github.xxd763795151.fsconsole.node.service.NodeAccessService;
import io.github.xxd763795151.fsconsole.security.SecurityUtils;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.Locale;

/**
 * Profile / 网关 / 注册的运行态操作入口。接口注解只做粗粒度校验，
 * 实际下发命令的风险等级、映射权限与二次确认由 {@link SipControlService} 统一判定。
 */
@RestController
@RequestMapping("/api/sip")
public class SipControlController {

    private final SipControlService service;
    private final NodeAccessService access;

    public SipControlController(SipControlService service, NodeAccessService access) {
        this.service = service;
        this.access = access;
    }

    @PostMapping("/profiles/{nodeId}/{profile}/{action}")
    @PreAuthorize("hasAuthority('profile:control')")
    public Result<SipControlService.OpResult> profile(@PathVariable long nodeId, @PathVariable String profile,
                                                      @PathVariable String action,
                                                      @RequestBody(required = false) ConfirmBody body) {
        return Result.ok(service.profile(SecurityUtils.currentUser(), access.check(nodeId), profile,
                parse(SipControlService.ProfileAction.class, action), body != null && body.confirmed()));
    }

    @PostMapping("/gateways/{nodeId}/{profile}/{name}/{action}")
    @PreAuthorize("hasAuthority('gateway:control')")
    public Result<SipControlService.OpResult> gateway(@PathVariable long nodeId, @PathVariable String profile,
                                                      @PathVariable String name, @PathVariable String action,
                                                      @RequestBody(required = false) ConfirmBody body) {
        return Result.ok(service.gateway(SecurityUtils.currentUser(), access.check(nodeId), profile, name,
                parse(SipControlService.GatewayAction.class, action), body != null && body.confirmed()));
    }

    @PostMapping("/registrations/{nodeId}/{profile}/flush")
    @PreAuthorize("hasAuthority('registration:control')")
    public Result<SipControlService.OpResult> flush(@PathVariable long nodeId, @PathVariable String profile,
                                                    @RequestBody FlushBody body) {
        return Result.ok(service.flushRegistration(SecurityUtils.currentUser(), access.check(nodeId), profile,
                body.user(), body.callId(), body.scope(), body.confirmed()));
    }

    private static <E extends Enum<E>> E parse(Class<E> type, String value) {
        try {
            return Enum.valueOf(type, value.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw BizException.badRequest("不支持的操作: " + value);
        }
    }

    public record ConfirmBody(boolean confirmed) {
    }

    public record FlushBody(String user, String callId, SipControlService.FlushScope scope, boolean confirmed) {
    }
}
