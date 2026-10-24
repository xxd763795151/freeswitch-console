package io.github.xxd763795151.fsconsole.system.role;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("sys_role_permission")
public class RolePermissionEntity {

    private Long roleId;
    private Long permissionId;
}
