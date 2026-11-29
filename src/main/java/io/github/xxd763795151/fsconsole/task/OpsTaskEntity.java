package io.github.xxd763795151.fsconsole.task;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("fs_ops_task")
public class OpsTaskEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String requestId;
    /** {@link OpsType}。 */
    private String opType;
    private String title;
    /** COMMAND 类任务的命令（已脱敏）。 */
    private String command;
    private String riskLevel;
    /** {@link OpsTaskStatus}。 */
    private String status;
    private String statusNote;
    private Boolean cancelRequested;
    private Boolean stopOnFailure;
    private Integer totalCount;
    private Integer successCount;
    private Integer failedCount;
    private Integer cancelledCount;
    private Integer maxConcurrency;
    private Integer timeoutSec;
    private Long userId;
    private String username;
    private String clientIp;
    private LocalDateTime createdAt;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
    private LocalDateTime updatedAt;
}
