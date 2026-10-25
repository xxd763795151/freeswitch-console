package io.github.xxd763795151.fsconsole.console;

import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.Result;
import io.github.xxd763795151.fsconsole.console.CommandCatalog.Param;
import io.github.xxd763795151.fsconsole.node.service.NodeAccessService;
import io.github.xxd763795151.fsconsole.security.SecurityUtils;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.Map;

/**
 * 可管理命令模板：查看与执行需要 command:execute（执行时另按实际命令授权），维护需要 command:template。
 */
@RestController
@RequestMapping("/api/console/templates")
public class CommandTemplateController {

    private final CommandTemplateService service;
    private final NodeAccessService access;

    public CommandTemplateController(CommandTemplateService service, NodeAccessService access) {
        this.service = service;
        this.access = access;
    }

    /** all=true 时包含已停用模板（需要 command:template）。 */
    @GetMapping
    @PreAuthorize("hasAuthority('command:execute') or hasAuthority('command:template')")
    public Result<List<CommandTemplateService.TemplateView>> list(@RequestParam(defaultValue = "false") boolean all) {
        if (all && !SecurityUtils.hasPermission("command:template")) {
            throw BizException.forbidden("查看全部模板需要权限 command:template");
        }
        return Result.ok(service.list(all));
    }

    @GetMapping("/{id}")
    @PreAuthorize("hasAuthority('command:execute') or hasAuthority('command:template')")
    public Result<CommandTemplateService.TemplateView> get(@PathVariable long id) {
        return Result.ok(service.get(id));
    }

    @PostMapping("/preview")
    @PreAuthorize("hasAuthority('command:execute') or hasAuthority('command:template')")
    public Result<CommandTemplateService.Preview> preview(@RequestBody PreviewBody body) {
        return Result.ok(service.preview(body.template(), body.params() == null ? List.of() : body.params(), body.values()));
    }

    @PostMapping("/{id}/execute")
    @PreAuthorize("hasAuthority('command:execute')")
    public Result<ConsoleService.ExecuteResult> execute(@PathVariable long id, @RequestBody ExecuteBody body) {
        return Result.ok(service.execute(SecurityUtils.currentUser(), access.check(body.nodeId()), id, body.params(),
                body.mode(), body.confirmed()));
    }

    @PostMapping
    @PreAuthorize("hasAuthority('command:template')")
    public Result<CommandTemplateService.TemplateView> create(@RequestBody CommandTemplateService.TemplateRequest body) {
        return Result.ok(service.create(SecurityUtils.currentUser(), body));
    }

    @PutMapping("/{id}")
    @PreAuthorize("hasAuthority('command:template')")
    public Result<CommandTemplateService.TemplateView> update(@PathVariable long id,
                                                              @RequestBody CommandTemplateService.TemplateRequest body) {
        return Result.ok(service.update(SecurityUtils.currentUser(), id, body));
    }

    @PostMapping("/{id}/enable")
    @PreAuthorize("hasAuthority('command:template')")
    public Result<CommandTemplateService.TemplateView> enable(@PathVariable long id) {
        return Result.ok(service.setEnabled(SecurityUtils.currentUser(), id, true));
    }

    @PostMapping("/{id}/disable")
    @PreAuthorize("hasAuthority('command:template')")
    public Result<CommandTemplateService.TemplateView> disable(@PathVariable long id) {
        return Result.ok(service.setEnabled(SecurityUtils.currentUser(), id, false));
    }

    @DeleteMapping("/{id}")
    @PreAuthorize("hasAuthority('command:template')")
    public Result<Void> delete(@PathVariable long id) {
        service.delete(id);
        return Result.ok();
    }

    public record PreviewBody(String template, List<Param> params, Map<String, String> values) {
    }

    public record ExecuteBody(Long nodeId, Map<String, String> params, ConsoleService.Mode mode, boolean confirmed) {
    }
}
