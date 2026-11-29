package io.github.xxd763795151.fsconsole.retention;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.github.xxd763795151.fsconsole.alarm.AlarmEngine;
import io.github.xxd763795151.fsconsole.alarm.AlarmMaintenanceEntity;
import io.github.xxd763795151.fsconsole.alarm.AlarmMaintenanceMapper;
import io.github.xxd763795151.fsconsole.alarm.AlarmRecordEntity;
import io.github.xxd763795151.fsconsole.alarm.AlarmRecordMapper;
import io.github.xxd763795151.fsconsole.collector.MetricSampleEntity;
import io.github.xxd763795151.fsconsole.collector.MetricSampleMapper;
import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.console.CommandHistoryEntity;
import io.github.xxd763795151.fsconsole.console.CommandHistoryMapper;
import io.github.xxd763795151.fsconsole.node.entity.NodeConnLogEntity;
import io.github.xxd763795151.fsconsole.node.mapper.NodeConnLogMapper;
import io.github.xxd763795151.fsconsole.siptest.SipTestTaskEntity;
import io.github.xxd763795151.fsconsole.siptest.SipTestTaskMapper;
import io.github.xxd763795151.fsconsole.system.audit.AuditEntity;
import io.github.xxd763795151.fsconsole.system.audit.AuditMapper;
import io.github.xxd763795151.fsconsole.system.audit.AuditService;
import io.github.xxd763795151.fsconsole.system.setting.Setting;
import io.github.xxd763795151.fsconsole.system.setting.SettingsService;
import io.github.xxd763795151.fsconsole.task.OpsTaskEntity;
import io.github.xxd763795151.fsconsole.task.OpsTaskItemEntity;
import io.github.xxd763795151.fsconsole.task.OpsTaskItemMapper;
import io.github.xxd763795151.fsconsole.task.OpsTaskMapper;
import io.github.xxd763795151.fsconsole.task.OpsTaskStatus;
import io.github.xxd763795151.fsconsole.trace.SipTraceService;
import io.github.xxd763795151.fsconsole.trace.SipTraceSessionEntity;
import io.github.xxd763795151.fsconsole.trace.SipTraceSessionMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * 数据保留清理：每日低峰执行；按主键小批量删除（每批独立短事务），批间休眠，
 * 单次运行限时，不与写入任务长时间竞争。H2 与 MySQL 使用相同的保留规则。
 */
@Service
public class RetentionService {

    private static final Logger log = LoggerFactory.getLogger(RetentionService.class);
    private static final Duration MAX_RUN = Duration.ofMinutes(10);
    private static final long PAUSE_MS = 200;

    private final AuditMapper auditMapper;
    private final CommandHistoryMapper historyMapper;
    private final MetricSampleMapper metricMapper;
    private final NodeConnLogMapper connLogMapper;
    private final SipTestTaskMapper sipTestMapper;
    private final OpsTaskMapper taskMapper;
    private final OpsTaskItemMapper taskItemMapper;
    private final AlarmRecordMapper alarmRecordMapper;
    private final AlarmMaintenanceMapper maintenanceMapper;
    private final SipTraceSessionMapper sipTraceMapper;
    private final SettingsService settings;
    private final AuditService auditService;
    private final AtomicBoolean running = new AtomicBoolean();
    private volatile LocalDate lastRunDate;
    private volatile CleanupReport lastReport;
    /** 每个实例使用固定的分钟偏移，避免整点集中执行。 */
    private final int minuteOffset = (int) (Math.random() * 50) + 5;

    public RetentionService(AuditMapper auditMapper, CommandHistoryMapper historyMapper, MetricSampleMapper metricMapper,
                            NodeConnLogMapper connLogMapper, SipTestTaskMapper sipTestMapper, OpsTaskMapper taskMapper,
                            OpsTaskItemMapper taskItemMapper, AlarmRecordMapper alarmRecordMapper,
                            AlarmMaintenanceMapper maintenanceMapper, SipTraceSessionMapper sipTraceMapper,
                            SettingsService settings, AuditService auditService) {
        this.auditMapper = auditMapper;
        this.historyMapper = historyMapper;
        this.metricMapper = metricMapper;
        this.connLogMapper = connLogMapper;
        this.sipTestMapper = sipTestMapper;
        this.taskMapper = taskMapper;
        this.taskItemMapper = taskItemMapper;
        this.alarmRecordMapper = alarmRecordMapper;
        this.maintenanceMapper = maintenanceMapper;
        this.sipTraceMapper = sipTraceMapper;
        this.settings = settings;
        this.auditService = auditService;
    }

    public record CleanupReport(Instant startedAt, long durationMs, Map<String, Long> deleted, boolean completed,
                                String error) {
    }

    @Scheduled(cron = "0 * * * * *")
    public void tick() {
        LocalDateTime now = LocalDateTime.now();
        if (now.getHour() == settings.intValue(Setting.RETENTION_HOUR) && now.getMinute() == minuteOffset
                && !now.toLocalDate().equals(lastRunDate)) {
            lastRunDate = now.toLocalDate();
            Thread.ofVirtual().name("retention").start(this::runSafely);
        }
    }

    public CleanupReport runNow() {
        if (running.get()) {
            throw BizException.conflict("清理任务正在执行");
        }
        return runSafely();
    }

    private CleanupReport runSafely() {
        if (!running.compareAndSet(false, true)) {
            return lastReport;
        }
        Instant started = Instant.now();
        Instant deadline = started.plus(MAX_RUN);
        Map<String, Long> deleted = new LinkedHashMap<>();
        String error = null;
        boolean completed = true;
        try {
            LocalDateTime now = LocalDateTime.now();
            completed &= purge("操作审计", deleted, deadline, auditMapper, AuditEntity::getId,
                    Wrappers.<AuditEntity>lambdaQuery().select(AuditEntity::getId)
                            .lt(AuditEntity::getCreatedAt, now.minusDays(settings.intValue(Setting.RETENTION_AUDIT_DAYS))),
                    ids -> Wrappers.<AuditEntity>lambdaQuery().in(AuditEntity::getId, ids));
            completed &= purge("命令历史", deleted, deadline, historyMapper, CommandHistoryEntity::getId,
                    Wrappers.<CommandHistoryEntity>lambdaQuery().select(CommandHistoryEntity::getId)
                            .lt(CommandHistoryEntity::getCreatedAt, now.minusDays(settings.intValue(Setting.RETENTION_COMMAND_DAYS))),
                    ids -> Wrappers.<CommandHistoryEntity>lambdaQuery().in(CommandHistoryEntity::getId, ids));
            long metricCutoff = System.currentTimeMillis() - Duration.ofDays(settings.intValue(Setting.RETENTION_METRIC_DAYS)).toMillis();
            completed &= purge("监控指标", deleted, deadline, metricMapper, MetricSampleEntity::getId,
                    Wrappers.<MetricSampleEntity>lambdaQuery().select(MetricSampleEntity::getId)
                            .lt(MetricSampleEntity::getSampleTime, metricCutoff),
                    ids -> Wrappers.<MetricSampleEntity>lambdaQuery().in(MetricSampleEntity::getId, ids));
            completed &= purge("连接状态记录", deleted, deadline, connLogMapper, NodeConnLogEntity::getId,
                    Wrappers.<NodeConnLogEntity>lambdaQuery().select(NodeConnLogEntity::getId)
                            .lt(NodeConnLogEntity::getCreatedAt, now.minusDays(settings.intValue(Setting.RETENTION_CONN_LOG_DAYS))),
                    ids -> Wrappers.<NodeConnLogEntity>lambdaQuery().in(NodeConnLogEntity::getId, ids));
            // 只清理已结束的测试任务
            completed &= purge("终端测试记录", deleted, deadline, sipTestMapper, SipTestTaskEntity::getId,
                    Wrappers.<SipTestTaskEntity>lambdaQuery().select(SipTestTaskEntity::getId)
                            .isNotNull(SipTestTaskEntity::getResult)
                            .lt(SipTestTaskEntity::getStartedAt, now.minusDays(settings.intValue(Setting.RETENTION_SIP_TEST_DAYS))),
                    ids -> Wrappers.<SipTestTaskEntity>lambdaQuery().in(SipTestTaskEntity::getId, ids));
            // 只清理已结束的运维任务；没有外键，先删任务项再删任务
            LocalDateTime taskCutoff = now.minusDays(settings.intValue(Setting.RETENTION_TASK_DAYS));
            completed &= purge("运维任务", deleted, deadline, taskMapper, OpsTaskEntity::getId,
                    Wrappers.<OpsTaskEntity>lambdaQuery().select(OpsTaskEntity::getId)
                            .notIn(OpsTaskEntity::getStatus, OpsTaskStatus.PENDING.name(), OpsTaskStatus.RUNNING.name())
                            .lt(OpsTaskEntity::getFinishedAt, taskCutoff),
                    ids -> Wrappers.<OpsTaskEntity>lambdaQuery().in(OpsTaskEntity::getId, ids),
                    ids -> taskItemMapper.delete(Wrappers.<OpsTaskItemEntity>lambdaQuery().in(OpsTaskItemEntity::getTaskId, ids)));
            LocalDateTime alarmCutoff = now.minusDays(settings.intValue(Setting.RETENTION_ALARM_DAYS));
            // 只清理已恢复的告警；告警中的记录不清理
            completed &= purge("已恢复告警", deleted, deadline, alarmRecordMapper, AlarmRecordEntity::getId,
                    Wrappers.<AlarmRecordEntity>lambdaQuery().select(AlarmRecordEntity::getId)
                            .eq(AlarmRecordEntity::getStatus, AlarmEngine.RESOLVED)
                            .lt(AlarmRecordEntity::getResolvedAt, alarmCutoff),
                    ids -> Wrappers.<AlarmRecordEntity>lambdaQuery().in(AlarmRecordEntity::getId, ids));
            completed &= purge("维护窗口", deleted, deadline, maintenanceMapper, AlarmMaintenanceEntity::getId,
                    Wrappers.<AlarmMaintenanceEntity>lambdaQuery().select(AlarmMaintenanceEntity::getId)
                            .lt(AlarmMaintenanceEntity::getEndsAt, alarmCutoff),
                    ids -> Wrappers.<AlarmMaintenanceEntity>lambdaQuery().in(AlarmMaintenanceEntity::getId, ids));
            // 进行中、待关闭或关闭失败（平台开启的跟踪可能仍未关闭）的 SIP Trace 会话不清理
            completed &= purge("SIP Trace 会话", deleted, deadline, sipTraceMapper, SipTraceSessionEntity::getId,
                    Wrappers.<SipTraceSessionEntity>lambdaQuery().select(SipTraceSessionEntity::getId)
                            .ne(SipTraceSessionEntity::getStatus, SipTraceService.Status.ACTIVE.name())
                            .notIn(SipTraceSessionEntity::getOffStatus, SipTraceService.OffStatus.PENDING.name(),
                                    SipTraceService.OffStatus.FAILED.name())
                            .lt(SipTraceSessionEntity::getEndedAt, now.minusDays(settings.intValue(Setting.RETENTION_SIP_TRACE_DAYS))),
                    ids -> Wrappers.<SipTraceSessionEntity>lambdaQuery().in(SipTraceSessionEntity::getId, ids));
        } catch (RuntimeException e) {
            error = e.getMessage();
            completed = false;
            log.warn("数据清理失败: {}", e.getMessage());
        } finally {
            running.set(false);
        }
        long durationMs = Duration.between(started, Instant.now()).toMillis();
        CleanupReport report = new CleanupReport(started, durationMs, deleted, completed, error);
        lastReport = report;
        log.info("数据清理完成: {} 耗时 {}ms{}", deleted, durationMs, completed ? "" : "（未全部完成，下次继续）");
        auditService.record("SYSTEM_CLEANUP", null, "数据保留清理", deleted.toString(), error == null,
                completed ? "完成" : "未全部完成" + (error == null ? "（达到单次运行时长上限）" : ": " + error), durationMs);
        return report;
    }

    /**
     * @return 是否已清理完（未超时）
     */
    private <T> boolean purge(String label, Map<String, Long> deleted, Instant deadline, BaseMapper<T> mapper,
                              Function<T, Long> idOf,
                              com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<T> select,
                              Function<List<Long>, com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<T>> deleteBy) {
        return purge(label, deleted, deadline, mapper, idOf, select, deleteBy, ids -> {
        });
    }

    /**
     * @param beforeDelete 删除本批记录前执行（例如先删除关联的子表记录）
     */
    private <T> boolean purge(String label, Map<String, Long> deleted, Instant deadline, BaseMapper<T> mapper,
                              Function<T, Long> idOf,
                              com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<T> select,
                              Function<List<Long>, com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper<T>> deleteBy,
                              Consumer<List<Long>> beforeDelete) {
        int batch = settings.intValue(Setting.RETENTION_BATCH_SIZE);
        long total = 0;
        while (Instant.now().isBefore(deadline)) {
            List<Long> ids = mapper.selectPage(Page.of(1, batch, false), select).getRecords().stream().map(idOf).toList();
            if (ids.isEmpty()) {
                deleted.put(label, total);
                return true;
            }
            beforeDelete.accept(ids);
            total += mapper.delete(deleteBy.apply(ids));
            if (ids.size() < batch) {
                deleted.put(label, total);
                return true;
            }
            try {
                Thread.sleep(PAUSE_MS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        deleted.put(label, total);
        return false;
    }

    public CleanupReport lastReport() {
        return lastReport;
    }
}
