package io.github.xxd763795151.fsconsole.node.entity;

import com.baomidou.mybatisplus.annotation.TableName;
import lombok.AllArgsConstructor;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@NoArgsConstructor
@AllArgsConstructor
@TableName("fs_node_group_rel")
public class NodeGroupRelEntity {

    private Long nodeId;
    private Long groupId;
}
