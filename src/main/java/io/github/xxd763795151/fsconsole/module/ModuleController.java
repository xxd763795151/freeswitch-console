package io.github.xxd763795151.fsconsole.module;

import io.github.xxd763795151.fsconsole.common.Result;
import io.github.xxd763795151.fsconsole.node.service.NodeAccessService;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 模块查询（V1.0 只读；加载/卸载可通过命令控制台在权限控制下执行）。
 */
@RestController
@RequestMapping("/api/modules")
@PreAuthorize("hasAuthority('module:view')")
public class ModuleController {

    private final ModuleService moduleService;
    private final NodeAccessService access;

    public ModuleController(ModuleService moduleService, NodeAccessService access) {
        this.moduleService = moduleService;
        this.access = access;
    }

    @GetMapping("/{nodeId}")
    public Result<ModuleService.ModuleList> list(@PathVariable long nodeId,
                                                 @RequestParam(defaultValue = "false") boolean refresh) {
        return Result.ok(moduleService.list(access.check(nodeId), refresh));
    }
}
