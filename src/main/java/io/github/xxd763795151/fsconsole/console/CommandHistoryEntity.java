package io.github.xxd763795151.fsconsole.console;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

@Data
@TableName("fs_command_history")
public class CommandHistoryEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long userId;
    private String username;
    private Long nodeId;
    private String nodeName;
    /** 已脱敏的命令。 */
    private String command;
    /** API / BGAPI。 */
    private String mode;
    private String riskLevel;
    /** SUCCESS / FAILED / ERROR / TIMEOUT / SUBMITTED / REJECTED。 */
    private String status;
    private Long durationMs;
    private String jobUuid;
    /** 已脱敏的结果摘要。 */
    private String resultSummary;
    private LocalDateTime createdAt;
}
