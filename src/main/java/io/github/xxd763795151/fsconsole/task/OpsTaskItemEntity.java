package io.github.xxd763795151.fsconsole.task;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 任务在单个节点上的执行记录。 */
@Data
@TableName("fs_ops_task_item")
public class OpsTaskItemEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long taskId;
    private Long nodeId;
    private String nodeName;
    private Integer seq;
    /** {@link OpsItemStatus}。 */
    private String status;
    /** TEXT / JSON。 */
    private String resultType;
    private String resultSummary;
    /** 已脱敏、按上限截断的结果。 */
    private String resultText;
    private Boolean truncated;
    private String errorMsg;
    private Integer commandCount;
    private LocalDateTime startedAt;
    private LocalDateTime finishedAt;
    private Long durationMs;
    private LocalDateTime updatedAt;
}
