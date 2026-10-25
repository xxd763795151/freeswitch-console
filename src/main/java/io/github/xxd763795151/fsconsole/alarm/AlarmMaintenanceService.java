package io.github.xxd763795151.fsconsole.alarm;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.PageResult;
import io.github.xxd763795151.fsconsole.common.Validators;
import io.github.xxd763795151.fsconsole.node.dto.NodeInfo;
import io.github.xxd763795151.fsconsole.security.LoginUser;
import io.github.xxd763795151.fsconsole.system.audit.AuditContext;
import io.github.xxd763795151.fsconsole.system.audit.Audited;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Clock;
import java.time.Duration;
import java.time.LocalDateTime;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * 节点维护窗口：维护期间不产生该节点的新告警（已有告警继续按条件恢复）。只影响平台告警，不改变 FreeSWITCH。
 */
@Service
public class AlarmMaintenanceService {

    static final Duration MAX_WINDOW = Duration.ofDays(7);
    static final Duration MAX_LEAD = Duration.ofDays(30);

    private final AlarmMaintenanceMapper mapper;
    private final Clock clock;

    public AlarmMaintenanceService(AlarmMaintenanceMapper mapper, Clock clock) {
        this.mapper = mapper;
        this.clock = clock;
    }

    /**
     * @param durationMin 未指定 endsAt 时的维护时长（分钟，从开始时间算起，避免浏览器与服务端时区不一致）
     */
    public record CreateRequest(Long nodeId, String reason, LocalDateTime startsAt, LocalDateTime endsAt,
                                Integer durationMin) {
    }

    /**
     * @param active 当前处于维护期
     */
    public record MaintenanceView(long id, long nodeId, String nodeName, String reason, LocalDateTime startsAt,
                                  LocalDateTime endsAt, LocalDateTime endedEarlyAt, String createdBy,
                                  LocalDateTime createdAt, boolean active) {
    }

    /** 当前处于维护期的节点。 */
    public Set<Long> activeNodeIds() {
        LocalDateTime now = LocalDateTime.now(clock);
        Set<Long> ids = new HashSet<>();
        mapper.selectList(activeQuery(now)).forEach(m -> ids.add(m.getNodeId()));
        return ids;
    }

    public PageResult<MaintenanceView> list(long page, long size, Long nodeId, boolean onlyActive, Set<Long> accessible) {
        if (accessible != null && accessible.isEmpty()) {
            return new PageResult<>(0, page, size, List.of());
        }
        LocalDateTime now = LocalDateTime.now(clock);
        LambdaQueryWrapper<AlarmMaintenanceEntity> w = onlyActive ? activeQuery(now) : Wrappers.<AlarmMaintenanceEntity>lambdaQuery();
        w.eq(nodeId != null, AlarmMaintenanceEntity::getNodeId, nodeId)
                .in(accessible != null, AlarmMaintenanceEntity::getNodeId, accessible == null ? List.of() : accessible)
                .orderByDesc(AlarmMaintenanceEntity::getId);
        return PageResult.of(mapper.selectPage(Page.of(page, Math.min(size, 100)), w), m -> view(m, now));
    }

    public long nodeOf(long id) {
        return load(id).getNodeId();
    }

    @Audited(value = "ALARM_MAINTENANCE_START", node = "#node.id()")
    public MaintenanceView create(LoginUser user, NodeInfo node, CreateRequest req) {
        String reason = req.reason() == null ? null : req.reason().trim();
        if (!StringUtils.hasText(reason)) {
            throw BizException.badRequest("请填写维护原因");
        }
        Validators.safeText(reason, "维护原因", 500);
        LocalDateTime now = LocalDateTime.now(clock);
        LocalDateTime starts = req.startsAt() == null || req.startsAt().isBefore(now) ? now : req.startsAt();
        LocalDateTime ends = req.endsAt() != null ? req.endsAt()
                : req.durationMin() == null ? null : starts.plusMinutes(req.durationMin());
        if (ends == null || !ends.isAfter(starts)) {
            throw BizException.badRequest("结束时间必须晚于开始时间");
        }
        if (Duration.between(starts, ends).compareTo(MAX_WINDOW) > 0) {
            throw BizException.badRequest("单个维护窗口最长 7 天");
        }
        if (Duration.between(now, starts).compareTo(MAX_LEAD) > 0) {
            throw BizException.badRequest("维护窗口最多提前 30 天安排");
        }
        AlarmMaintenanceEntity m = new AlarmMaintenanceEntity();
        m.setNodeId(node.id());
        m.setNodeName(node.name());
        m.setReason(reason);
        m.setStartsAt(starts);
        m.setEndsAt(ends);
        m.setCreatedBy(user.getUsername());
        m.setCreatedAt(now);
        mapper.insert(m);
        AuditContext.target(node.name());
        AuditContext.result("维护 " + starts + " ~ " + ends + "：" + reason);
        return view(m, now);
    }

    @Audited(value = "ALARM_MAINTENANCE_END", target = "'#' + #id")
    public MaintenanceView end(LoginUser user, long id) {
        AlarmMaintenanceEntity m = load(id);
        LocalDateTime now = LocalDateTime.now(clock);
        if (m.getEndedEarlyAt() != null || !m.getEndsAt().isAfter(now)) {
            throw BizException.conflict("维护窗口已结束");
        }
        m.setEndedEarlyAt(now);
        mapper.updateById(m);
        AuditContext.target(m.getNodeName() + " #" + id);
        AuditContext.result("提前结束维护（" + user.getUsername() + "）");
        return view(m, now);
    }

    private static LambdaQueryWrapper<AlarmMaintenanceEntity> activeQuery(LocalDateTime now) {
        return Wrappers.<AlarmMaintenanceEntity>lambdaQuery()
                .le(AlarmMaintenanceEntity::getStartsAt, now)
                .gt(AlarmMaintenanceEntity::getEndsAt, now)
                .isNull(AlarmMaintenanceEntity::getEndedEarlyAt);
    }

    private AlarmMaintenanceEntity load(long id) {
        AlarmMaintenanceEntity m = mapper.selectById(id);
        if (m == null) {
            throw BizException.notFound("维护窗口不存在");
        }
        return m;
    }

    private static MaintenanceView view(AlarmMaintenanceEntity m, LocalDateTime now) {
        boolean active = m.getEndedEarlyAt() == null && !m.getStartsAt().isAfter(now) && m.getEndsAt().isAfter(now);
        return new MaintenanceView(m.getId(), m.getNodeId(), m.getNodeName(), m.getReason(), m.getStartsAt(), m.getEndsAt(),
                m.getEndedEarlyAt(), m.getCreatedBy(), m.getCreatedAt(), active);
    }
}
