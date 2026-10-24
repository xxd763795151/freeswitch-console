package io.github.xxd763795151.fsconsole.node.entity;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("fs_node")
public class NodeEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
    private String description;
    private String host;
    private Integer port;
    /** AES-GCM 加密后的 ESL 密码，永不返回前端。 */
    private String passwordEnc;
    private Boolean enabled;
    private Integer connectTimeoutMs;
    private Integer commandTimeoutMs;
    private LocalDateTime createdAt;
    private LocalDateTime updatedAt;
}
