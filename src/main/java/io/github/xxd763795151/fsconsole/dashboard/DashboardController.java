package io.github.xxd763795151.fsconsole.dashboard;

import io.github.xxd763795151.fsconsole.common.Result;
import io.github.xxd763795151.fsconsole.node.service.NodeAccessService;
import io.github.xxd763795151.fsconsole.security.SecurityUtils;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/**
 * 工作台。
 */
@RestController
@RequestMapping("/api/dashboard")
@PreAuthorize("hasAuthority('dashboard:view')")
public class DashboardController {

    private final NodeAccessService access;
    private final DashboardService dashboardService;

    public DashboardController(NodeAccessService access, DashboardService dashboardService) {
        this.access = access;
        this.dashboardService = dashboardService;
    }

    @GetMapping
    public Result<DashboardService.Dashboard> overview(@RequestParam(required = false) Long nodeId,
                                                       @RequestParam(required = false) Long groupId) {
        return Result.ok(dashboardService.overview(access.resolveScope(nodeId, groupId), nodeId,
                SecurityUtils.hasPermission("audit:view")));
    }
}
