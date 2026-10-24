package io.github.xxd763795151.fsconsole.system.role;

import io.github.xxd763795151.fsconsole.common.Result;
import org.springframework.security.access.prepost.PreAuthorize;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;

@RestController
@RequestMapping("/api")
public class RoleController {

    private final RoleService roleService;

    public RoleController(RoleService roleService) {
        this.roleService = roleService;
    }

    /** 用户管理页面分配角色时也需要角色列表。 */
    @GetMapping("/roles")
    @PreAuthorize("hasAuthority('role:manage') or hasAuthority('user:manage')")
    public Result<List<RoleService.RoleView>> list() {
        return Result.ok(roleService.list());
    }

    @GetMapping("/permissions")
    @PreAuthorize("hasAuthority('role:manage')")
    public Result<List<PermissionEntity>> permissions() {
        return Result.ok(roleService.permissions());
    }

    @PostMapping("/roles")
    @PreAuthorize("hasAuthority('role:manage')")
    public Result<Long> create(@RequestBody RoleService.RoleRequest body) {
        return Result.ok(roleService.create(body));
    }

    @PutMapping("/roles/{id}")
    @PreAuthorize("hasAuthority('role:manage')")
    public Result<Void> update(@PathVariable Long id, @RequestBody RoleService.RoleRequest body) {
        roleService.update(id, body);
        return Result.ok();
    }

    @DeleteMapping("/roles/{id}")
    @PreAuthorize("hasAuthority('role:manage')")
    public Result<Void> delete(@PathVariable Long id) {
        roleService.delete(id);
        return Result.ok();
    }
}
