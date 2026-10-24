package io.github.xxd763795151.fsconsole.siptest;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * 终端测试任务。A 端为发起测试的注册终端；双终端测试时 B 端为被桥接的终端。
 */
@Data
@TableName("fs_sip_test_task")
public class SipTestTaskEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    /** 前端每次提交生成，用于防止重复提交造成重复呼叫。 */
    private String requestId;
    /** {@link SipTestType}。 */
    private String testType;
    /** {@link SipTestPhase}。 */
    private String phase;
    /** {@link SipTestResult}，进行中为 null。 */
    private String result;
    /** 节点连接中断或平台重启后尚未核验实际通话状态。 */
    private Boolean unconfirmed;
    /** 结束原因 / 失败原因。 */
    private String resultMsg;
    private Long userId;
    private String username;
    private Long nodeId;
    private String nodeName;
    private String aProfile;
    private String aUser;
    private String aContact;
    private String aCallId;
    private String bProfile;
    private String bUser;
    private String bContact;
    private String bCallId;
    /** 已脱敏的音频地址。 */
    private String audio;
    private Integer loops;
    /** 已完成播放次数，仅在收到播放事件时更新。 */
    private Integer playedCount;
    private Integer ringTimeoutA;
    private Integer ringTimeoutB;
    private Integer maxDurationSec;
    private String callerIdName;
    private String callerIdNumber;
    private String uuidA;
    private String uuidB;
    private String jobUuid;
    private LocalDateTime aAnsweredAt;
    private LocalDateTime bAnsweredAt;
    private LocalDateTime bridgedAt;
    private String aHangupCause;
    private String bHangupCause;
    private String aDetail;
    private String bDetail;
    private Boolean cancelRequested;
    private LocalDateTime startedAt;
    private LocalDateTime endedAt;
    private Long durationMs;
    private LocalDateTime updatedAt;
}
