package io.github.xxd763795151.fsconsole.call;

import io.github.xxd763795151.fsconsole.common.Result;
import io.github.xxd763795151.fsconsole.node.dto.NodeInfo;
import io.github.xxd763795151.fsconsole.node.service.NodeAccessService;
import io.github.xxd763795151.fsconsole.system.setting.Setting;
import io.github.xxd763795151.fsconsole.system.setting.SettingsService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

@RestController
@RequestMapping("/api/calls")
public class CallController {

    private final CallService callService;
    private final NodeAccessService access;
    private final SettingsService settings;

    public CallController(CallService callService, NodeAccessService access, SettingsService settings) {
        this.callService = callService;
        this.access = access;
        this.settings = settings;
    }

    @GetMapping("/channels")
    @PreAuthorize("hasAuthority('call:view')")
    public Result<CallService.ChannelList> channels(@RequestParam(required = false) Long nodeId,
                                                    @RequestParam(required = false) Long groupId,
                                                    @RequestParam(required = false) String uuid,
                                                    @RequestParam(required = false) String callerNumber,
                                                    @RequestParam(required = false) String destination,
                                                    @RequestParam(required = false) String state,
                                                    @RequestParam(required = false) String keyword,
                                                    @RequestParam(required = false) String callId,
                                                    @RequestParam(defaultValue = "false") boolean refresh) {
        List<NodeInfo> nodes = access.resolveScope(nodeId, groupId);
        return Result.ok(callService.list(nodes,
                new CallService.ChannelQuery(uuid, callerNumber, destination, state, keyword, callId), refresh));
    }

    /** 根据 UUID 定位所在节点。 */
    @GetMapping("/locate")
    @PreAuthorize("hasAuthority('call:view')")
    public Result<List<Long>> locate(@RequestParam String uuid, @RequestParam(required = false) Long groupId) {
        return Result.ok(callService.locate(access.resolveScope(null, groupId), uuid));
    }

    @GetMapping("/{nodeId}/{uuid}")
    @PreAuthorize("hasAuthority('call:view')")
    public Result<CallService.ChannelDetail> detail(@PathVariable long nodeId, @PathVariable String uuid) {
        return Result.ok(callService.detail(access.check(nodeId), uuid));
    }

    @GetMapping("/options")
    @PreAuthorize("hasAuthority('call:view')")
    public Result<Map<String, Object>> options() {
        return Result.ok(Map.of(
                "hangupCauses", CallService.HANGUP_CAUSES.stream().sorted().toList(),
                "setvarWhitelist", settings.list(Setting.CALL_SETVAR_WHITELIST),
                "recordingDir", settings.string(Setting.CALL_RECORDING_DIR)));
    }

    @PostMapping("/{nodeId}/{uuid}/hangup")
    @PreAuthorize("hasAuthority('call:hangup')")
    public Result<String> hangup(@PathVariable long nodeId, @PathVariable String uuid, @RequestBody ActionBody body) {
        return Result.ok(callService.hangup(access.check(nodeId), uuid, body.cause(), body.confirmed()));
    }

    @PostMapping("/{nodeId}/{uuid}/transfer")
    @PreAuthorize("hasAuthority('call:transfer')")
    public Result<String> transfer(@PathVariable long nodeId, @PathVariable String uuid, @RequestBody ActionBody body) {
        return Result.ok(callService.transfer(access.check(nodeId), uuid,
                new CallService.TransferRequest(body.destination(), body.leg(), body.dialplan(), body.context()),
                body.confirmed()));
    }

    @PostMapping("/{nodeId}/{uuid}/hold")
    @PreAuthorize("hasAuthority('call:control')")
    public Result<String> hold(@PathVariable long nodeId, @PathVariable String uuid, @RequestBody ActionBody body) {
        return Result.ok(callService.hold(access.check(nodeId), uuid, body.hold() == null || body.hold(), body.confirmed()));
    }

    @PostMapping("/{nodeId}/{uuid}/record")
    @PreAuthorize("hasAuthority('call:control')")
    public Result<String> record(@PathVariable long nodeId, @PathVariable String uuid, @RequestBody ActionBody body) {
        return Result.ok(callService.record(access.check(nodeId), uuid, body.start() == null || body.start(),
                body.fileName(), body.confirmed()));
    }

    @PostMapping("/{nodeId}/{uuid}/setvar")
    @PreAuthorize("hasAuthority('call:setvar')")
    public Result<String> setvar(@PathVariable long nodeId, @PathVariable String uuid, @RequestBody ActionBody body) {
        return Result.ok(callService.setVariable(access.check(nodeId), uuid, body.name(), body.value(), body.confirmed()));
    }

    public record ActionBody(boolean confirmed, String cause, String destination, String leg, String dialplan,
                             String context, Boolean hold, Boolean start, String fileName, String name, String value) {
    }
}
