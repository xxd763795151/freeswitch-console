package io.github.xxd763795151.fsconsole.module;

import io.github.xxd763795151.fsconsole.common.BizException;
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

import java.util.Locale;

/**
 * 模块查询与加载 / 卸载 / 重载。操作所需的 module:load / module:unload、高风险的 command:dangerous
 * 及关键模块保护由服务端按实际命令判定，与命令控制台一致。
 */
@RestController
@RequestMapping("/api/modules")
public class ModuleController {

    private final ModuleService moduleService;
    private final NodeAccessService access;

    public ModuleController(ModuleService moduleService, NodeAccessService access) {
        this.moduleService = moduleService;
        this.access = access;
    }

    @GetMapping("/{nodeId}")
    @PreAuthorize("hasAuthority('module:view')")
    public Result<ModuleService.ModuleList> list(@PathVariable long nodeId,
                                                 @RequestParam(defaultValue = "false") boolean refresh) {
        return Result.ok(moduleService.list(access.check(nodeId), refresh));
    }

    @PostMapping("/{nodeId}/{module}/{action}")
    @PreAuthorize("hasAnyAuthority('module:load', 'module:unload')")
    public Result<ModuleService.OpResult> control(@PathVariable long nodeId, @PathVariable String module,
                                                  @PathVariable String action,
                                                  @RequestBody(required = false) ConfirmBody body) {
        ModuleService.Action a;
        try {
            a = ModuleService.Action.valueOf(action.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw BizException.badRequest("不支持的操作: " + action);
        }
        return Result.ok(moduleService.control(SecurityUtils.currentUser(), access.check(nodeId), module, a,
                body != null && body.confirmed()));
    }

    public record ConfirmBody(boolean confirmed) {
    }
}
