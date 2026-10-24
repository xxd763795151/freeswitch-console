package io.github.xxd763795151.fsconsole.system.audit;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("fs_operation_audit")
public class AuditEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String username;
    private String clientIp;
    private String opType;
    private Long nodeId;
    private String nodeName;
    private String target;
    private String detail;
    private Boolean success;
    private String resultMsg;
    private Long durationMs;
    private LocalDateTime createdAt;
}
