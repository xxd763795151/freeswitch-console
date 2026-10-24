package io.github.xxd763795151.fsconsole.node.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("fs_node_conn_log")
public class NodeConnLogEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long nodeId;
    private String fromState;
    private String toState;
    private String message;
    private LocalDateTime createdAt;
}
