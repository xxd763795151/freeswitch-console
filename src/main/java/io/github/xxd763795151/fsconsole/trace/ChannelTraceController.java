package io.github.xxd763795151.fsconsole.trace;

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
 * 通话追踪：开启 / 延长 / 停止需要 trace:control，查看采集到的事件需要 trace:view；均校验节点范围。
 * 事件通过 afterSeq 游标轮询获取。
 */
@RestController
@RequestMapping("/api/traces/channel")
public class ChannelTraceController {

    private final ChannelTraceService service;
    private final NodeAccessService access;

    public ChannelTraceController(ChannelTraceService service, NodeAccessService access) {
        this.service = service;
        this.access = access;
    }

    @PostMapping
    @PreAuthorize("hasAuthority('trace:control')")
    public Result<ChannelTraceService.SessionView> start(@RequestBody StartBody body) {
        return Result.ok(service.start(SecurityUtils.currentUser(), access.check(body.nodeId()),
                new ChannelTraceService.StartRequest(body.uuid(), body.callerNumber(), body.destinationNumber(),
                        body.durationMin())));
    }

    @PostMapping("/{id}/extend")
    @PreAuthorize("hasAuthority('trace:control')")
    public Result<ChannelTraceService.SessionView> extend(@PathVariable long id, @RequestBody(required = false) ExtendBody body) {
        access.check(service.nodeOf(id));
        return Result.ok(service.extend(id, body == null || body.minutes() == null ? 10 : body.minutes()));
    }

    @PostMapping("/{id}/stop")
    @PreAuthorize("hasAuthority('trace:control')")
    public Result<ChannelTraceService.SessionView> stop(@PathVariable long id) {
        access.check(service.nodeOf(id));
        return Result.ok(service.stop(id, null));
    }

    @GetMapping
    @PreAuthorize("hasAuthority('trace:view')")
    public Result<List<ChannelTraceService.SessionView>> list() {
        return Result.ok(service.list(access.accessibleNodeIds(SecurityUtils.currentUser())));
    }

    @GetMapping("/{id}/events")
    @PreAuthorize("hasAuthority('trace:view')")
    public Result<ChannelTraceService.EventPage> events(@PathVariable long id,
                                                        @RequestParam(defaultValue = "0") long afterSeq,
                                                        @RequestParam(defaultValue = "200") int limit) {
        access.check(service.nodeOf(id));
        return Result.ok(service.events(id, afterSeq, limit));
    }

    /** 平台已采集到的指定 Channel 的事件（仅限仍在内存中的追踪会话）。 */
    @GetMapping("/uuid/{nodeId}/{uuid}/events")
    @PreAuthorize("hasAuthority('trace:view')")
    public Result<List<TraceEventView>> eventsOf(@PathVariable long nodeId, @PathVariable String uuid) {
        access.check(nodeId);
        return Result.ok(service.eventsOf(nodeId, uuid));
    }

    public record StartBody(Long nodeId, String uuid, String callerNumber, String destinationNumber, Integer durationMin) {
    }

    public record ExtendBody(Integer minutes) {
    }
}
