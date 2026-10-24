package io.github.xxd763795151.fsconsole.system.role;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("sys_role")
public class RoleEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String code;
    private String name;
    private String description;
    private Boolean builtin;
    /** true 表示可访问全部节点；false 时仅可访问 sys_role_node_group 中关联分组下的节点。 */
    private Boolean allNodes;
    private LocalDateTime createdAt;
}
