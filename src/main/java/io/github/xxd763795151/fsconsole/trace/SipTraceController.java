package io.github.xxd763795151.fsconsole.trace;

import io.github.xxd763795151.fsconsole.common.PageResult;
import io.github.xxd763795151.fsconsole.common.Result;
import io.github.xxd763795151.fsconsole.node.service.NodeAccessService;
import io.github.xxd763795151.fsconsole.security.SecurityUtils;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

/**
 * SIP Trace：开始 / 续期 / 停止 / 补发关闭需要 trace:control，查看会话与报文需要 trace:view；均校验节点范围。
 * 托管模式需要实际开启 siptrace 时由服务端返回 428 触发二次确认。报文通过 afterSeq 游标轮询获取。
 */
@RestController
@RequestMapping("/api/sip-trace")
public class SipTraceController {

    private final SipTraceService service;
    private final NodeAccessService access;

    public SipTraceController(SipTraceService service, NodeAccessService access) {
        this.service = service;
        this.access = access;
    }

    @PostMapping("/sessions")
    @PreAuthorize("hasAuthority('trace:control')")
    public Result<SipTraceService.SessionView> start(@RequestBody StartBody body) {
        return Result.ok(service.start(SecurityUtils.currentUser(), access.check(body.nodeId()),
                new SipTraceService.StartRequest(body.profile(), body.mode(), body.requestId(), body.leaseMin(),
                        body.confirmed())));
    }

    @PostMapping("/sessions/{id}/renew")
    @PreAuthorize("hasAuthority('trace:control')")
    public Result<SipTraceService.SessionView> renew(@PathVariable long id, @RequestBody(required = false) RenewBody body) {
        access.check(service.nodeOf(id));
        return Result.ok(service.renew(id, body == null ? null : body.minutes()));
    }

    @PostMapping("/sessions/{id}/stop")
    @PreAuthorize("hasAuthority('trace:control')")
    public Result<SipTraceService.SessionView> stop(@PathVariable long id) {
        access.check(service.nodeOf(id));
        return Result.ok(service.stop(SecurityUtils.currentUser(), id));
    }

    @PostMapping("/sessions/{id}/retry-off")
    @PreAuthorize("hasAuthority('trace:control')")
    public Result<SipTraceService.SessionView> retryOff(@PathVariable long id, @RequestBody(required = false) ConfirmBody body) {
        return Result.ok(service.retryOff(SecurityUtils.currentUser(), access.check(service.nodeOf(id)), id,
                body != null && body.confirmed()));
    }

    @GetMapping("/sessions")
    @PreAuthorize("hasAuthority('trace:view')")
    public Result<PageResult<SipTraceService.SessionView>> list(@RequestParam(defaultValue = "1") long page,
                                                                @RequestParam(defaultValue = "20") long size,
                                                                @RequestParam(required = false) Long nodeId,
                                                                @RequestParam(required = false) Boolean active) {
        if (nodeId != null) {
            access.check(nodeId);
        }
        return Result.ok(service.list(page, size, nodeId, active, access.accessibleNodeIds(SecurityUtils.currentUser())));
    }

    @GetMapping("/sessions/{id}")
    @PreAuthorize("hasAuthority('trace:view')")
    public Result<SipTraceService.SessionView> get(@PathVariable long id) {
        access.check(service.nodeOf(id));
        return Result.ok(service.get(id));
    }

    @GetMapping("/sessions/{id}/messages")
    @PreAuthorize("hasAuthority('trace:view')")
    public Result<SipTraceService.MessagePage> messages(@PathVariable long id,
                                                        @RequestParam(defaultValue = "0") long afterSeq,
                                                        @RequestParam(required = false) String callId,
                                                        @RequestParam(required = false) String keyword,
                                                        @RequestParam(defaultValue = "200") int limit) {
        access.check(service.nodeOf(id));
        return Result.ok(service.messages(id, afterSeq, callId, keyword, limit));
    }

    @GetMapping("/sessions/{id}/calls")
    @PreAuthorize("hasAuthority('trace:view')")
    public Result<List<SipTraceService.CallSummary>> calls(@PathVariable long id) {
        access.check(service.nodeOf(id));
        return Result.ok(service.calls(id));
    }

    @GetMapping("/nodes/{nodeId}/status")
    @PreAuthorize("hasAuthority('trace:view')")
    public Result<SipTraceService.NodeStatus> status(@PathVariable long nodeId) {
        return Result.ok(service.status(access.check(nodeId)));
    }

    public record StartBody(Long nodeId, String profile, SipTraceService.Mode mode, String requestId, Integer leaseMin,
                            boolean confirmed) {
    }

    public record RenewBody(Integer minutes) {
    }

    public record ConfirmBody(boolean confirmed) {
    }
}
