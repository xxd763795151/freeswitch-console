package io.github.xxd763795151.fsconsole.alarm;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.PageResult;
import io.github.xxd763795151.fsconsole.common.Validators;
import io.github.xxd763795151.fsconsole.security.LoginUser;
import io.github.xxd763795151.fsconsole.system.audit.AuditContext;
import io.github.xxd763795151.fsconsole.system.audit.Audited;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.LocalDateTime;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * 告警查询与确认。所有查询按用户可访问的节点范围过滤；确认只记录处理人与说明，不改变告警状态（告警仍按条件恢复）。
 */
@Service
public class AlarmQueryService {

    private static final int MAX_ACTIVE = 500;

    private final AlarmRecordMapper mapper;
    private final AlarmEngine engine;
    private final AlarmMaintenanceService maintenance;
    private final Clock clock;

    public AlarmQueryService(AlarmRecordMapper mapper, AlarmEngine engine, AlarmMaintenanceService maintenance, Clock clock) {
        this.mapper = mapper;
        this.engine = engine;
        this.maintenance = maintenance;
        this.clock = clock;
    }

    /**
     * @param inMaintenance 节点当前处于维护窗口
     */
    public record RecordView(long id, long ruleId, String ruleName, String alarmType, String typeLabel, String severity,
                             long nodeId, String nodeName, String objectKey, String status, String message,
                             String triggerValue, String lastValue, int occurrence, LocalDateTime pendingSince,
                             LocalDateTime firedAt, LocalDateTime lastSeenAt, LocalDateTime resolvedAt,
                             String resolveReason, Long durationSec, boolean acked, String ackedBy,
                             LocalDateTime ackedAt, String ackComment, boolean inMaintenance) {
    }

    /**
     * @param bySeverity 告警中的数量（按级别）
     * @param latest     最严重、最新的若干条告警
     */
    public record Summary(int firing, int unacked, Map<String, Integer> bySeverity, List<RecordView> latest,
                          int maintenanceNodes, AlarmEngine.EngineStatus engine) {
    }

    public record RecordQuery(long page, long size, String status, String severity, String alarmType, Long nodeId,
                              Long ruleId, LocalDateTime from, LocalDateTime to) {
    }

    public Summary summary(Set<Long> accessible) {
        List<RecordView> active = active(accessible, null);
        Map<String, Integer> bySeverity = new LinkedHashMap<>();
        for (AlarmSeverity s : AlarmSeverity.values()) {
            bySeverity.put(s.name(), 0);
        }
        int unacked = 0;
        for (RecordView r : active) {
            bySeverity.merge(r.severity(), 1, Integer::sum);
            if (!r.acked()) {
                unacked++;
            }
        }
        Set<Long> maint = maintenance.activeNodeIds();
        int maintNodes = (int) maint.stream().filter(id -> accessible == null || accessible.contains(id)).count();
        return new Summary(active.size(), unacked, bySeverity, active.stream().limit(5).toList(), maintNodes, engine.status());
    }

    /** 告警中的记录，按级别、触发时间倒序。 */
    public List<RecordView> active(Set<Long> accessible, Long nodeId) {
        if (accessible != null && accessible.isEmpty()) {
            return List.of();
        }
        LambdaQueryWrapper<AlarmRecordEntity> w = Wrappers.<AlarmRecordEntity>lambdaQuery()
                .eq(AlarmRecordEntity::getStatus, AlarmEngine.FIRING)
                .eq(nodeId != null, AlarmRecordEntity::getNodeId, nodeId)
                .in(accessible != null, AlarmRecordEntity::getNodeId, accessible == null ? List.of() : accessible)
                .orderByDesc(AlarmRecordEntity::getFiredAt);
        Set<Long> maint = maintenance.activeNodeIds();
        return mapper.selectPage(Page.of(1, MAX_ACTIVE, false), w).getRecords().stream()
                .sorted(Comparator.comparingInt((AlarmRecordEntity r) -> AlarmSeverity.rankOf(r.getSeverity())).reversed()
                        .thenComparing(AlarmRecordEntity::getFiredAt, Comparator.reverseOrder()))
                .map(r -> view(r, maint)).toList();
    }

    public PageResult<RecordView> records(RecordQuery q, Set<Long> accessible) {
        if (accessible != null && accessible.isEmpty()) {
            return new PageResult<>(0, q.page(), q.size(), List.of());
        }
        LambdaQueryWrapper<AlarmRecordEntity> w = Wrappers.<AlarmRecordEntity>lambdaQuery()
                .eq(StringUtils.hasText(q.status()), AlarmRecordEntity::getStatus, q.status())
                .eq(StringUtils.hasText(q.severity()), AlarmRecordEntity::getSeverity, q.severity())
                .eq(StringUtils.hasText(q.alarmType()), AlarmRecordEntity::getAlarmType, q.alarmType())
                .eq(q.nodeId() != null, AlarmRecordEntity::getNodeId, q.nodeId())
                .eq(q.ruleId() != null, AlarmRecordEntity::getRuleId, q.ruleId())
                .ge(q.from() != null, AlarmRecordEntity::getFiredAt, q.from())
                .le(q.to() != null, AlarmRecordEntity::getFiredAt, q.to())
                .in(accessible != null, AlarmRecordEntity::getNodeId, accessible == null ? List.of() : accessible)
                .orderByDesc(AlarmRecordEntity::getFiredAt);
        Set<Long> maint = maintenance.activeNodeIds();
        return PageResult.of(mapper.selectPage(Page.of(q.page(), Math.min(q.size(), 200)), w), r -> view(r, maint));
    }

    public long nodeOf(long id) {
        return load(id).getNodeId();
    }

    @Audited(value = "ALARM_ACK", target = "'#' + #id")
    public RecordView ack(LoginUser user, long id, String comment) {
        AlarmRecordEntity r = load(id);
        String c = comment == null || comment.isBlank() ? null : Validators.safeText(comment.trim(), "处理说明", 500);
        LocalDateTime now = LocalDateTime.now(clock);
        mapper.update(null, Wrappers.<AlarmRecordEntity>lambdaUpdate()
                .eq(AlarmRecordEntity::getId, id)
                .set(AlarmRecordEntity::getAcked, true)
                .set(AlarmRecordEntity::getAckedBy, user.getUsername())
                .set(AlarmRecordEntity::getAckedAt, now)
                .set(AlarmRecordEntity::getAckComment, c));
        AuditContext.target(r.getRuleName() + " / " + r.getNodeName() + " / " + r.getObjectKey());
        AuditContext.result("已确认" + (c == null ? "" : "：" + c));
        return view(load(id), maintenance.activeNodeIds());
    }

    private AlarmRecordEntity load(long id) {
        AlarmRecordEntity r = mapper.selectById(id);
        if (r == null) {
            throw BizException.notFound("告警记录不存在");
        }
        return r;
    }

    static RecordView view(AlarmRecordEntity r, Set<Long> maintenanceNodes) {
        AlarmType type = AlarmEngine.typeOf(r.getAlarmType());
        return new RecordView(r.getId(), r.getRuleId(), r.getRuleName(), r.getAlarmType(),
                type == null ? r.getAlarmType() : type.label(), r.getSeverity(), r.getNodeId(), r.getNodeName(),
                r.getObjectKey(), r.getStatus(), r.getMessage(), r.getTriggerValue(), r.getLastValue(),
                r.getOccurrence() == null ? 1 : r.getOccurrence(), r.getPendingSince(), r.getFiredAt(), r.getLastSeenAt(),
                r.getResolvedAt(), r.getResolveReason(), r.getDurationSec(), Boolean.TRUE.equals(r.getAcked()), r.getAckedBy(),
                r.getAckedAt(), r.getAckComment(), maintenanceNodes.contains(r.getNodeId()));
    }
}
