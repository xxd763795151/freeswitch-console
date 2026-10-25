package io.github.xxd763795151.fsconsole.alarm;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 告警记录。active_key 只在告警中（FIRING）时有值，唯一约束保证同一规则 + 节点 + 对象只有一条活动告警；
 * 恢复后置空。规则与节点名称为触发时的快照。告警引擎与确认操作都只按需更新各自的列（UpdateWrapper），互不覆盖。
 */
@Data
@TableName("fs_alarm_record")
public class AlarmRecordEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String activeKey;
    private Long ruleId;
    private String ruleName;
    private String alarmType;
    private String severity;
    private Long nodeId;
    private String nodeName;
    /** 告警对象：节点为 "-"，网关为 profile/name，Profile 为名称，采集任务为任务名。 */
    private String objectKey;
    /** FIRING / RESOLVED。 */
    private String status;
    private String message;
    private String triggerValue;
    private String lastValue;
    private Integer occurrence;
    private LocalDateTime pendingSince;
    private LocalDateTime firedAt;
    private LocalDateTime lastSeenAt;
    private LocalDateTime resolvedAt;
    private String resolveReason;
    private Long durationSec;
    private Boolean acked;
    private String ackedBy;
    private LocalDateTime ackedAt;
    private String ackComment;
}
