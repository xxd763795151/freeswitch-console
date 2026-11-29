package io.github.xxd763795151.fsconsole.alarm;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/** 告警规则。预置规则（builtin）可修改阈值与启停，不能删除。 */
@Data
@TableName("fs_alarm_rule")
public class AlarmRuleEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String name;
    /** {@link AlarmType}。 */
    private String alarmType;
    /** {@link AlarmSeverity}。 */
    private String severity;
    private Boolean enabled;
    private Boolean builtin;
    /** ALL / GROUP / NODE。 */
    private String scopeType;
    private Long scopeId;
    private Double thresholdValue;
    /** {@link AlarmType.ThresholdMode}。 */
    private String thresholdMode;
    private Double recoveryValue;
    /** 条件持续满足多久后触发（秒）。 */
    private Integer durationSec;
    /** 恢复条件持续满足多久后恢复（秒），用于防抖。 */
    private Integer recoverySec;
    /** 恢复后该时长内再次触发时重新打开原记录（分钟）。 */
    private Integer cooldownMin;
    /** 类型相关参数（JSON），目前支持 objects：限定的网关 / Profile 名。 */
    private String params;
    private String description;
    private String createdByName;
    private LocalDateTime createdAt;
    private String updatedByName;
    private LocalDateTime updatedAt;
}
