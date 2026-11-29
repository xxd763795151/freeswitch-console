package io.github.xxd763795151.fsconsole.trace;

import com.baomidou.mybatisplus.annotation.IdType;
import com.baomidou.mybatisplus.annotation.TableId;
import com.baomidou.mybatisplus.annotation.TableName;
import lombok.Data;

import java.time.LocalDateTime;

/**
 * SIP Trace 会话。持久化的目的是记录平台对 siptrace 开关的归属：平台重启或连接中断后，
 * 据此对平台自己开启、已不再需要的跟踪补发关闭，不关闭平台外开启的跟踪。
 */
@Data
@TableName("fs_sip_trace_session")
public class SipTraceSessionEntity {

    @TableId(type = IdType.AUTO)
    private Long id;
    private String requestId;
    private Long nodeId;
    private String nodeName;
    private String profile;
    /** {@link SipTraceService.Mode}。 */
    private String mode;
    /** ACTIVE / ENDED / FAILED。 */
    private String status;
    /** 本会话开始时平台是否下发了 siptrace on。 */
    private Boolean turnedOn;
    /** {@link SipTraceService.OffStatus}，会话进行中为 null。 */
    private String offStatus;
    private Integer offAttempts;
    private String offError;
    private LocalDateTime offAt;
    private Long userId;
    private String username;
    private LocalDateTime startedAt;
    private LocalDateTime leaseUntil;
    private LocalDateTime maxUntil;
    private LocalDateTime endedAt;
    private String endReason;
    private String stoppedBy;
    private Integer capturedCount;
    private Integer droppedCount;
    private LocalDateTime updatedAt;
}
