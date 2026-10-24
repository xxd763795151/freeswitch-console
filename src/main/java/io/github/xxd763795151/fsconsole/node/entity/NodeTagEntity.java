package io.github.xxd763795151.fsconsole.node.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

@Data
@TableName("fs_node_tag")
public class NodeTagEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
}
