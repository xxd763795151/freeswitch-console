package io.github.xxd763795151.fsconsole.task;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.MaskUtils;
import io.github.xxd763795151.fsconsole.node.dto.NodeInfo;
import io.github.xxd763795151.fsconsole.node.service.NodeDirectory;
import io.github.xxd763795151.fsconsole.system.audit.AuditService;
import io.github.xxd763795151.fsconsole.system.setting.Setting;
import io.github.xxd763795151.fsconsole.system.setting.SettingsService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.context.event.ApplicationReadyEvent;
import org.springframework.context.event.EventListener;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;

/**
 * 运维任务执行器（单实例、内存调度、数据库留痕）。
 * <ul>
 *   <li>单任务并发节点数有上限；同一节点同一时间只执行一个批量任务项，避免批量操作占满节点通道；</li>
 *   <li>下发前先同步写库将任务项置为 RUNNING，写库失败则不下发；</li>
 *   <li>取消只影响尚未下发的节点，已下发的命令不能撤回；本地等待超时不代表远端已停止；</li>
 *   <li>平台重启后不重放：RUNNING 项标记为结果未知，PENDING 项标记为未下发取消。</li>
 * </ul>
 */
@Component
public class OpsTaskExecutor {

    private static final Logger log = LoggerFactory.getLogger(OpsTaskExecutor.class);
    private static final int SUMMARY_MAX = 1000;

    private final OpsTaskMapper taskMapper;
    private final OpsTaskItemMapper itemMapper;
    private final OpsOperations operations;
    private final NodeDirectory directory;
    private final SettingsService settings;
    private final AuditService auditService;
    private final Map<Long, Running> running = new ConcurrentHashMap<>();
    private final Map<Long, Semaphore> nodeSlots = new ConcurrentHashMap<>();

    public OpsTaskExecutor(OpsTaskMapper taskMapper, OpsTaskItemMapper itemMapper, OpsOperations operations,
                           NodeDirectory directory, SettingsService settings, AuditService auditService) {
        this.taskMapper = taskMapper;
        this.itemMapper = itemMapper;
        this.operations = operations;
        this.directory = directory;
        this.settings = settings;
        this.auditService = auditService;
    }

    /** 正在执行的任务（内存）。 */
    private static final class Running {
        final OpsTaskEntity task;
        final List<OpsTaskItemEntity> items;
        final OpsOperations.Spec spec;
        final Instant deadline;
        volatile boolean cancelRequested;
        volatile boolean stopped;
        volatile boolean deadlineReached;

        Running(OpsTaskEntity task, List<OpsTaskItemEntity> items, OpsOperations.Spec spec) {
            this.task = task;
            this.items = items;
            this.spec = spec;
            this.deadline = Instant.now().plusSeconds(task.getTimeoutSec());
        }
    }

    public int activeCount() {
        return running.size();
    }

    public boolean isRunning(long taskId) {
        return running.containsKey(taskId);
    }

    /** 当前内存中的任务项状态（执行中任务的进度以内存为准）。 */
    public List<OpsTaskItemEntity> liveItems(long taskId) {
        Running r = running.get(taskId);
        return r == null ? null : r.items;
    }

    public void submit(OpsTaskEntity task, List<OpsTaskItemEntity> items, OpsOperations.Spec spec) {
        Running r = new Running(task, items, spec);
        running.put(task.getId(), r);
        Thread.ofVirtual().name("ops-task-" + task.getId()).start(() -> {
            try {
                run(r);
            } catch (RuntimeException e) {
                log.error("运维任务 {} 执行异常: {}", task.getId(), e.getMessage(), e);
                finish(r);
            } finally {
                running.remove(task.getId());
            }
        });
    }

    /**
     * 请求取消：尚未下发的节点不再下发；已下发的命令继续等待结果，不能撤回。
     *
     * @return false 表示任务已结束
     */
    public boolean cancel(long taskId) {
        Running r = running.get(taskId);
        if (r == null) {
            return false;
        }
        r.cancelRequested = true;
        OpsTaskEntity update = new OpsTaskEntity();
        update.setId(taskId);
        update.setCancelRequested(true);
        update.setUpdatedAt(LocalDateTime.now());
        safeUpdate(update);
        return true;
    }

    // ------------------------------------------------------------------ execution

    private void run(Running r) {
        OpsTaskEntity task = r.task;
        synchronized (task) {
            task.setStatus(OpsTaskStatus.RUNNING.name());
            task.setStartedAt(LocalDateTime.now());
            task.setUpdatedAt(LocalDateTime.now());
            safeUpdate(task);
        }
        Semaphore taskSlots = new Semaphore(Math.max(1, task.getMaxConcurrency()));
        List<Thread> workers = new ArrayList<>();
        for (OpsTaskItemEntity item : r.items) {
            if (!acquire(taskSlots, r)) {
                cancelItem(r, item, reasonNotDispatched(r));
                continue;
            }
            if (r.cancelRequested || r.stopped || r.deadlineReached) {
                taskSlots.release();
                cancelItem(r, item, reasonNotDispatched(r));
                continue;
            }
            workers.add(Thread.ofVirtual().name("ops-task-" + task.getId() + "-" + item.getNodeId()).start(() -> {
                try {
                    runItem(r, item);
                } finally {
                    taskSlots.release();
                }
            }));
        }
        for (Thread t : workers) {
            try {
                t.join();
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        finish(r);
    }

    /** 等待任务内并发槽位，期间响应取消、失败即停与任务超时。 */
    private boolean acquire(Semaphore slots, Running r) {
        while (true) {
            if (r.cancelRequested || r.stopped) {
                return false;
            }
            if (!Instant.now().isBefore(r.deadline)) {
                r.deadlineReached = true;
                return false;
            }
            try {
                if (slots.tryAcquire(200, TimeUnit.MILLISECONDS)) {
                    return true;
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return false;
            }
        }
    }

    private void runItem(Running r, OpsTaskItemEntity item) {
        Semaphore nodeSlot = nodeSlots.computeIfAbsent(item.getNodeId(), id -> new Semaphore(1));
        boolean got = false;
        try {
            while (!got) {
                if (r.cancelRequested || r.stopped) {
                    cancelItem(r, item, reasonNotDispatched(r));
                    return;
                }
                if (!Instant.now().isBefore(r.deadline)) {
                    r.deadlineReached = true;
                    cancelItem(r, item, "任务超时，等待节点空闲时未下发");
                    return;
                }
                got = nodeSlot.tryAcquire(200, TimeUnit.MILLISECONDS);
            }
            NodeInfo node = directory.find(item.getNodeId()).orElse(null);
            if (node == null) {
                cancelItem(r, item, "节点已删除，未下发");
                return;
            }
            Duration remaining = Duration.between(Instant.now(), r.deadline);
            Duration timeout = Duration.ofSeconds(settings.intValue(Setting.TASK_ITEM_TIMEOUT_SEC));
            if (remaining.compareTo(timeout) < 0) {
                timeout = remaining;
            }
            if (timeout.isNegative() || timeout.isZero()) {
                r.deadlineReached = true;
                cancelItem(r, item, "任务超时，未下发");
                return;
            }
            // 下发前先持久化 RUNNING：平台此后若中断，重启时据此判定“结果未知”，不会重放
            synchronized (item) {
                item.setStatus(OpsItemStatus.RUNNING.name());
                item.setStartedAt(LocalDateTime.now());
                item.setUpdatedAt(LocalDateTime.now());
            }
            try {
                itemMapper.updateById(item);
            } catch (RuntimeException e) {
                complete(r, item, OpsItemStatus.FAILED, null, null, null, 0, "记录执行状态失败，命令未下发: " + e.getMessage());
                return;
            }
            try {
                OpsOperations.Outcome outcome = operations.run(r.spec, node, timeout);
                complete(r, item, outcome.ok() ? OpsItemStatus.SUCCESS : OpsItemStatus.FAILED, outcome.summary(),
                        outcome.text(), outcome.resultType(), outcome.commandCount(), null);
            } catch (BizException e) {
                OpsItemStatus status = e.getStatus() == HttpStatus.GATEWAY_TIMEOUT ? OpsItemStatus.TIMEOUT : OpsItemStatus.FAILED;
                complete(r, item, status, null, null, null, 1, e.getMessage());
            } catch (RuntimeException e) {
                complete(r, item, OpsItemStatus.FAILED, null, null, null, 1, e.getMessage());
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            cancelItem(r, item, "执行线程被中断，未下发");
        } finally {
            if (got) {
                nodeSlot.release();
            }
        }
    }

    private static String reasonNotDispatched(Running r) {
        if (r.cancelRequested) {
            return "任务已取消，未下发";
        }
        if (r.stopped) {
            return "前序节点执行失败，已按“失败即停”停止，未下发";
        }
        return "任务超时，未下发";
    }

    private void cancelItem(Running r, OpsTaskItemEntity item, String reason) {
        complete(r, item, OpsItemStatus.CANCELLED, null, null, null, 0, reason);
    }

    private void complete(Running r, OpsTaskItemEntity item, OpsItemStatus status, String summary, String text,
                          String resultType, int commandCount, String error) {
        int maxChars = settings.intValue(Setting.TASK_MAX_RESULT_CHARS);
        String masked = text == null ? null : MaskUtils.maskAuth(text);
        boolean truncated = masked != null && masked.length() > maxChars;
        synchronized (item) {
            item.setStatus(status.name());
            item.setResultSummary(summary == null ? null : MaskUtils.truncate(MaskUtils.maskAuth(summary), SUMMARY_MAX));
            item.setResultText(truncated ? masked.substring(0, maxChars) : masked);
            item.setTruncated(truncated);
            item.setResultType(resultType);
            item.setCommandCount(commandCount);
            item.setErrorMsg(error == null ? null : MaskUtils.truncate(MaskUtils.maskAuth(error), SUMMARY_MAX));
            LocalDateTime now = LocalDateTime.now();
            item.setFinishedAt(now);
            item.setDurationMs(item.getStartedAt() == null ? null : Duration.between(item.getStartedAt(), now).toMillis());
            item.setUpdatedAt(now);
        }
        try {
            itemMapper.updateById(item);
        } catch (RuntimeException e) {
            log.warn("保存任务项 {} 结果失败: {}", item.getId(), e.getMessage());
        }
        if ((status == OpsItemStatus.FAILED || status == OpsItemStatus.TIMEOUT) && Boolean.TRUE.equals(r.task.getStopOnFailure())) {
            r.stopped = true;
        }
        updateCounts(r);
    }

    private void updateCounts(Running r) {
        OpsTaskEntity task = r.task;
        synchronized (task) {
            int success = 0;
            int failed = 0;
            int cancelled = 0;
            for (OpsTaskItemEntity i : r.items) {
                OpsItemStatus s = OpsItemStatus.valueOf(i.getStatus());
                switch (s) {
                    case SUCCESS -> success++;
                    case FAILED, TIMEOUT, UNKNOWN -> failed++;
                    case CANCELLED -> cancelled++;
                    default -> {
                    }
                }
            }
            task.setSuccessCount(success);
            task.setFailedCount(failed);
            task.setCancelledCount(cancelled);
            task.setUpdatedAt(LocalDateTime.now());
            OpsTaskEntity update = new OpsTaskEntity();
            update.setId(task.getId());
            update.setSuccessCount(success);
            update.setFailedCount(failed);
            update.setCancelledCount(cancelled);
            update.setUpdatedAt(task.getUpdatedAt());
            safeUpdate(update);
        }
    }

    private void finish(Running r) {
        updateCounts(r);
        OpsTaskEntity task = r.task;
        boolean anyTimeout = r.items.stream().anyMatch(i -> OpsItemStatus.TIMEOUT.name().equals(i.getStatus()));
        OpsTaskStatus status;
        String note;
        synchronized (task) {
            int success = task.getSuccessCount();
            int failed = task.getFailedCount();
            int cancelled = task.getCancelledCount();
            if (r.cancelRequested) {
                status = OpsTaskStatus.CANCELLED;
                note = "已取消：" + cancelled + " 个节点未下发，" + (success + failed) + " 个节点已执行（已下发的命令不能撤回）";
            } else if (r.deadlineReached || anyTimeout) {
                status = OpsTaskStatus.TIMEOUT;
                note = "任务超时：成功 " + success + "，失败 / 超时 " + failed + "，未下发 " + cancelled
                        + "（超时节点为本地停止等待，远端可能仍在执行）";
            } else if (failed == 0 && cancelled == 0) {
                status = OpsTaskStatus.SUCCESS;
                note = "全部 " + success + " 个节点执行成功";
            } else if (success == 0) {
                status = OpsTaskStatus.FAILED;
                note = "失败 " + failed + " 个节点" + (cancelled > 0 ? "，" + cancelled + " 个节点未下发" : "");
            } else {
                status = OpsTaskStatus.PARTIAL;
                note = "成功 " + success + "，失败 " + failed + (cancelled > 0 ? "，未下发 " + cancelled : "");
            }
            if (r.stopped && !r.cancelRequested) {
                note += "；已按“失败即停”停止后续节点";
            }
            task.setStatus(status.name());
            task.setStatusNote(note);
            task.setFinishedAt(LocalDateTime.now());
            task.setUpdatedAt(LocalDateTime.now());
            safeUpdate(task);
        }
        auditService.recordFor(task.getUserId(), task.getUsername(), "OPS_TASK_RESULT", null,
                "#" + task.getId() + " " + task.getTitle(), task.getCommand(),
                status == OpsTaskStatus.SUCCESS, status + " " + note,
                task.getStartedAt() == null ? 0 : Duration.between(task.getStartedAt(), LocalDateTime.now()).toMillis());
    }

    private void safeUpdate(OpsTaskEntity task) {
        try {
            taskMapper.updateById(task);
        } catch (RuntimeException e) {
            log.warn("保存任务 {} 状态失败: {}", task.getId(), e.getMessage());
        }
    }

    // ------------------------------------------------------------------ recovery

    /** 平台重启后核对未结束的任务：不重放任何操作。 */
    @EventListener(ApplicationReadyEvent.class)
    public void recover() {
        List<OpsTaskEntity> unfinished;
        try {
            unfinished = taskMapper.selectList(Wrappers.<OpsTaskEntity>lambdaQuery()
                    .in(OpsTaskEntity::getStatus, OpsTaskStatus.PENDING.name(), OpsTaskStatus.RUNNING.name()));
        } catch (RuntimeException e) {
            log.warn("加载未结束的运维任务失败: {}", e.getMessage());
            return;
        }
        for (OpsTaskEntity task : unfinished) {
            if (running.containsKey(task.getId())) {
                continue;
            }
            List<OpsTaskItemEntity> items = itemMapper.selectList(Wrappers.<OpsTaskItemEntity>lambdaQuery()
                    .eq(OpsTaskItemEntity::getTaskId, task.getId()));
            int unknown = 0;
            int notSent = 0;
            for (OpsTaskItemEntity item : items) {
                if (OpsItemStatus.RUNNING.name().equals(item.getStatus())) {
                    item.setStatus(OpsItemStatus.UNKNOWN.name());
                    item.setErrorMsg("平台重启，执行结果未知（命令可能已在 FreeSWITCH 执行）");
                    unknown++;
                } else if (OpsItemStatus.PENDING.name().equals(item.getStatus())) {
                    item.setStatus(OpsItemStatus.CANCELLED.name());
                    item.setErrorMsg("平台重启，未下发");
                    notSent++;
                } else {
                    continue;
                }
                item.setFinishedAt(LocalDateTime.now());
                item.setUpdatedAt(LocalDateTime.now());
                itemMapper.updateById(item);
            }
            int success = (int) items.stream().filter(i -> OpsItemStatus.SUCCESS.name().equals(i.getStatus())).count();
            int cancelled = (int) items.stream().filter(i -> OpsItemStatus.CANCELLED.name().equals(i.getStatus())).count();
            int failed = items.size() - success - cancelled;
            task.setSuccessCount(success);
            task.setFailedCount(failed);
            task.setCancelledCount(cancelled);
            task.setStatus((success == 0 ? OpsTaskStatus.FAILED : OpsTaskStatus.PARTIAL).name());
            task.setStatusNote("平台重启导致任务中断：" + unknown + " 个节点结果未知，" + notSent + " 个节点未下发；不会自动重试");
            task.setFinishedAt(LocalDateTime.now());
            task.setUpdatedAt(LocalDateTime.now());
            taskMapper.updateById(task);
            log.info("运维任务 {} 因平台重启中断：结果未知 {}，未下发 {}", task.getId(), unknown, notSent);
        }
    }
}
