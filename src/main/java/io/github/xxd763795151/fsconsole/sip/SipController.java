package io.github.xxd763795151.fsconsole.sip;

import io.github.xxd763795151.fsconsole.common.Result;
import io.github.xxd763795151.fsconsole.node.service.NodeAccessService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/sip")
public class SipController {

    private final SipService sipService;
    private final SipControlService controlService;
    private final NodeAccessService access;

    public SipController(SipService sipService, SipControlService controlService, NodeAccessService access) {
        this.sipService = sipService;
        this.controlService = controlService;
        this.access = access;
    }

    @GetMapping("/profiles")
    @PreAuthorize("hasAuthority('profile:view')")
    public Result<SipService.ProfileList> profiles(@RequestParam(required = false) Long nodeId,
                                                   @RequestParam(required = false) Long groupId,
                                                   @RequestParam(defaultValue = "false") boolean refresh) {
        return Result.ok(sipService.profiles(access.resolveScope(nodeId, groupId), refresh));
    }

    @GetMapping("/profiles/{nodeId}/{profile}")
    @PreAuthorize("hasAuthority('profile:view')")
    public Result<Map<String, String>> profile(@PathVariable long nodeId, @PathVariable String profile) {
        return Result.ok(sipService.profileDetail(access.check(nodeId), profile));
    }

    /** 当前运行与曾经运行过的 Profile（供启动已停止的 Profile 选择）。 */
    @GetMapping("/profiles/{nodeId}/known")
    @PreAuthorize("hasAuthority('profile:view')")
    public Result<List<SipControlService.KnownProfile>> knownProfiles(@PathVariable long nodeId) {
        return Result.ok(controlService.knownProfiles(access.check(nodeId)));
    }

    @GetMapping("/gateways")
    @PreAuthorize("hasAuthority('gateway:view')")
    public Result<SipService.GatewayList> gateways(@RequestParam(required = false) Long nodeId,
                                                   @RequestParam(required = false) Long groupId,
                                                   @RequestParam(required = false) String profile,
                                                   @RequestParam(defaultValue = "false") boolean refresh) {
        return Result.ok(sipService.gateways(access.resolveScope(nodeId, groupId), profile, refresh));
    }

    @GetMapping("/gateways/{nodeId}/{name}")
    @PreAuthorize("hasAuthority('gateway:view')")
    public Result<SipService.GatewayRow> gateway(@PathVariable long nodeId, @PathVariable String name,
                                                 @RequestParam(required = false) String profile,
                                                 @RequestParam(defaultValue = "false") boolean refresh) {
        return Result.ok(sipService.gatewayDetail(access.check(nodeId), profile, name, refresh));
    }

    /** 注册诊断：指定用户在授权范围内的注册情况（按需查询）。 */
    @GetMapping("/registrations/diagnose")
    @PreAuthorize("hasAuthority('registration:view')")
    public Result<SipService.RegistrationDiagnosis> diagnoseRegistration(@RequestParam String user,
                                                                         @RequestParam(required = false) String domain,
                                                                         @RequestParam(required = false) Long nodeId,
                                                                         @RequestParam(required = false) Long groupId,
                                                                         @RequestParam(defaultValue = "false") boolean refresh) {
        return Result.ok(sipService.diagnoseRegistration(access.resolveScope(nodeId, groupId), user, domain, refresh));
    }

    @GetMapping("/registrations")
    @PreAuthorize("hasAuthority('registration:view')")
    public Result<SipService.RegistrationList> registrations(@RequestParam(required = false) Long nodeId,
                                                             @RequestParam(required = false) Long groupId,
                                                             @RequestParam(required = false) String profile,
                                                             @RequestParam(required = false) String user,
                                                             @RequestParam(required = false) String domain,
                                                             @RequestParam(required = false) String contact,
                                                             @RequestParam(defaultValue = "false") boolean refresh) {
        return Result.ok(sipService.registrations(access.resolveScope(nodeId, groupId), profile, user, domain,
                contact, refresh));
    }
}
