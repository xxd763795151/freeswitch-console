package io.github.xxd763795151.fsconsole.siptest;

import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.PageResult;
import io.github.xxd763795151.fsconsole.common.Result;
import io.github.xxd763795151.fsconsole.node.service.NodeAccessService;
import io.github.xxd763795151.fsconsole.security.LoginUser;
import io.github.xxd763795151.fsconsole.security.SecurityUtils;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.Map;

/**
 * SIP 终端测试。查看注册不代表可以发起测试：发起与结束测试分别需要 sip:test:* 权限，并校验节点范围。
 */
@RestController
@RequestMapping("/api/sip/tests")
public class SipTestController {

    private final SipTestService service;
    private final NodeAccessService access;

    public SipTestController(SipTestService service, NodeAccessService access) {
        this.service = service;
        this.access = access;
    }

    @PostMapping("/playback")
    @PreAuthorize("hasAuthority('sip:test:playback')")
    public Result<SipTestView> playback(@RequestBody PlaybackBody body) {
        if (body.target() == null) {
            throw BizException.badRequest("请指定目标终端");
        }
        return Result.ok(service.playback(SecurityUtils.currentUser(), access.check(body.target().nodeId()),
                new SipTestService.PlaybackRequest(body.target(), body.audio(), body.loops(), body.ringTimeoutSec(),
                        body.maxDurationSec(), body.callerIdName(), body.callerIdNumber(), body.requestId()),
                body.confirmed()));
    }

    @PostMapping("/bridge")
    @PreAuthorize("hasAuthority('sip:test:bridge')")
    public Result<SipTestView> bridge(@RequestBody BridgeBody body) {
        if (body.a() == null || body.b() == null) {
            throw BizException.badRequest("请指定 A、B 两端终端");
        }
        if (body.b().nodeId() != null && !body.b().nodeId().equals(body.a().nodeId())) {
            access.check(body.b().nodeId());
        }
        return Result.ok(service.bridge(SecurityUtils.currentUser(), access.check(body.a().nodeId()),
                new SipTestService.BridgeRequest(body.a(), body.b(), body.ringTimeoutA(), body.ringTimeoutB(),
                        body.maxDurationSec(), body.callerIdName(), body.callerIdNumber(), body.requestId()),
                body.confirmed()));
    }

    @PostMapping("/{id}/stop")
    @PreAuthorize("hasAuthority('sip:test:stop')")
    public Result<SipTestView> stop(@PathVariable long id, @RequestBody(required = false) StopBody body) {
        SipTestTaskEntity task = service.load(id);
        return Result.ok(service.stop(access.check(task.getNodeId()), id, body != null && body.confirmed()));
    }

    @GetMapping
    @PreAuthorize("hasAuthority('registration:view')")
    public Result<PageResult<SipTestView>> list(@RequestParam(defaultValue = "1") long page,
                                               @RequestParam(defaultValue = "20") long size,
                                               @RequestParam(required = false) Long nodeId,
                                               @RequestParam(required = false) String profile,
                                               @RequestParam(required = false) String callId,
                                               @RequestParam(required = false) String user,
                                               @RequestParam(required = false) Boolean activeOnly) {
        if (nodeId != null) {
            access.check(nodeId);
        }
        LoginUser me = SecurityUtils.currentUser();
        return Result.ok(service.list(new SipTestService.TaskQuery(page, size, nodeId, profile, callId, user, activeOnly),
                access.accessibleNodeIds(me)));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('registration:view')")
    public Result<SipTestView> detail(@PathVariable long id) {
        SipTestView view = service.view(id);
        access.check(view.nodeId());
        return Result.ok(view);
    }

    @GetMapping("/options")
    @PreAuthorize("hasAnyAuthority('sip:test:playback', 'sip:test:bridge')")
    public Result<Map<String, Object>> options(@RequestParam long nodeId) {
        return Result.ok(service.options(access.check(nodeId)));
    }

    public record PlaybackBody(SipTestService.TargetRef target, String audio, Integer loops, Integer ringTimeoutSec,
                               Integer maxDurationSec, String callerIdName, String callerIdNumber, String requestId,
                               boolean confirmed) {
    }

    public record BridgeBody(SipTestService.TargetRef a, SipTestService.TargetRef b, Integer ringTimeoutA,
                             Integer ringTimeoutB, Integer maxDurationSec, String callerIdName, String callerIdNumber,
                             String requestId, boolean confirmed) {
    }

    public record StopBody(boolean confirmed) {
    }
}
