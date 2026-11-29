package io.github.xxd763795151.fsconsole.alarm;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 节点维护窗口：窗口内不产生该节点的新告警（已有告警继续按条件恢复）。 */
@Data
@TableName("fs_alarm_maintenance")
public class AlarmMaintenanceEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private Long nodeId;
    private String nodeName;
    private String reason;
    private LocalDateTime startsAt;
    private LocalDateTime endsAt;
    /** 提前结束的时间，未提前结束为 null。 */
    private LocalDateTime endedEarlyAt;
    private String createdBy;
    private LocalDateTime createdAt;
}
