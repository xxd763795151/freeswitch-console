package io.github.xxd763795151.fsconsole.console;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.xxd763795151.esl.event.EslEvent;
import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.MaskUtils;
import io.github.xxd763795151.fsconsole.common.PageResult;
import io.github.xxd763795151.fsconsole.config.FsConsoleProperties;
import io.github.xxd763795151.fsconsole.esl.BackgroundJobListener;
import io.github.xxd763795151.fsconsole.esl.CommandAuthorizer;
import io.github.xxd763795151.fsconsole.esl.CommandRequest;
import io.github.xxd763795151.fsconsole.esl.CommandResult;
import io.github.xxd763795151.fsconsole.esl.CommandRisk;
import io.github.xxd763795151.fsconsole.esl.EslCommandGateway;
import io.github.xxd763795151.fsconsole.node.dto.NodeInfo;
import io.github.xxd763795151.fsconsole.security.LoginUser;
import io.github.xxd763795151.fsconsole.system.audit.AuditService;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.Locale;

/**
 * 命令控制台：原始 API / 后台 API 执行、Job 跟踪与命令历史。
 */
@Service
public class ConsoleService implements BackgroundJobListener {

    private static final Logger log = LoggerFactory.getLogger(ConsoleService.class);
    private static final int SUMMARY_MAX = 500;

    private final EslCommandGateway gateway;
    private final CommandAuthorizer authorizer;
    private final CommandHistoryMapper historyMapper;
    private final AuditService auditService;
    private final Duration jobTimeout;
    /** bgapi 任务跟踪（内存，过期自动清理）。 */
    private final Cache<String, JobState> jobs = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofHours(2))
            .maximumSize(5000)
            .build();
    /** 结果事件可能先于提交回执被处理，暂存尚未登记的 Job 结果。 */
    private final Cache<String, EslEvent> earlyResults = Caffeine.newBuilder()
            .expireAfterWrite(Duration.ofMinutes(1))
            .maximumSize(1000)
            .build();

    public ConsoleService(EslCommandGateway gateway, CommandAuthorizer authorizer, CommandHistoryMapper historyMapper,
                          AuditService auditService, FsConsoleProperties properties) {
        this.gateway = gateway;
        this.authorizer = authorizer;
        this.historyMapper = historyMapper;
        this.auditService = auditService;
        this.jobTimeout = properties.esl().jobTimeout();
    }

    public enum Mode { API, BGAPI }

    public record ExecuteResult(Long historyId, long nodeId, String nodeName, String command, String mode,
                                String riskLevel, String status, boolean ok, String output, boolean truncated,
                                long durationMs, String jobUuid, Instant executedAt) {
    }

    public ExecuteResult execute(LoginUser user, NodeInfo node, String rawCommand, Mode requestedMode, boolean confirmed) {
        if (!StringUtils.hasText(rawCommand)) {
            throw BizException.badRequest("命令不能为空");
        }
        String command = rawCommand.trim();
        Mode mode = requestedMode == null ? Mode.API : requestedMode;
        // 兼容 fs_cli 习惯：输入 "bgapi xxx" / "api xxx" 时自动识别模式
        String lower = command.toLowerCase(Locale.ROOT);
        if (lower.startsWith("bgapi ")) {
            mode = Mode.BGAPI;
            command = command.substring(6).trim();
        } else if (lower.startsWith("api ")) {
            command = command.substring(4).trim();
        }
        if (command.length() > 1000) {
            throw BizException.badRequest("命令长度不能超过 1000");
        }
        String masked = MaskUtils.maskAuth(command);
        CommandRisk risk;
        try {
            risk = authorizer.authorizeConsole(user, command, node.name(), confirmed);
        } catch (BizException e) {
            if (e.getCode() != CommandAuthorizer.CONFIRM_REQUIRED) {
                saveHistory(user, node, masked, mode, "FORBIDDEN", "REJECTED", 0, null, e.getMessage());
                auditService.record("COMMAND_EXECUTE", node.id(), masked, mode.name(), false, e.getMessage(), 0);
            }
            throw e;
        }

        long start = System.nanoTime();
        CommandRequest.Builder b = mode == Mode.API ? CommandRequest.api(node.id(), command)
                : CommandRequest.bgapi(node.id(), command);
        if (risk.heavy()) {
            b.heavy();
        }
        CommandResult r;
        try {
            r = gateway.executeSync(b.build());
        } catch (BizException e) {
            long ms = (System.nanoTime() - start) / 1_000_000;
            String status = e.getStatus().value() == 504 ? "TIMEOUT" : "ERROR";
            saveHistory(user, node, masked, mode, risk.level().name(), status, ms, null, e.getMessage());
            auditService.record("COMMAND_EXECUTE", node.id(), masked, mode.name() + " " + risk.level().name(),
                    false, e.getMessage(), ms);
            throw e;
        }
        // 状态变更类命令执行后使该节点缓存失效
        if (risk.level().requiresConfirm()) {
            gateway.invalidate(node.id());
        }
        String output = MaskUtils.maskAuth(r.body());
        String status;
        if (mode == Mode.BGAPI) {
            status = r.ok() ? "SUBMITTED" : "FAILED";
        } else {
            status = r.ok() ? "SUCCESS" : "FAILED";
        }
        Long historyId = saveHistory(user, node, masked, mode, risk.level().name(), status, r.durationMs(),
                r.jobUuid(), output);
        if (mode == Mode.BGAPI && r.ok() && r.jobUuid() != null) {
            jobs.put(r.jobUuid(), new JobState(r.jobUuid(), node.id(), node.name(), user.getId(), masked, historyId,
                    Instant.now(), "SUBMITTED", null, null));
            EslEvent early = earlyResults.getIfPresent(r.jobUuid());
            if (early != null) {
                earlyResults.invalidate(r.jobUuid());
                onBackgroundJob(node.id(), early);
            }
        }
        auditService.record("COMMAND_EXECUTE", node.id(), masked, mode.name() + " " + risk.level().name(),
                r.ok(), MaskUtils.truncate(r.text(), 200), r.durationMs());
        return new ExecuteResult(historyId, node.id(), node.name(), masked, mode.name(), risk.level().name(), status,
                r.ok(), output, r.truncated(), r.durationMs(), r.jobUuid(), r.executedAt());
    }

    private Long saveHistory(LoginUser user, NodeInfo node, String command, Mode mode, String risk, String status,
                             long durationMs, String jobUuid, String result) {
        try {
            CommandHistoryEntity h = new CommandHistoryEntity();
            h.setUserId(user.getId());
            h.setUsername(user.getUsername());
            h.setNodeId(node.id());
            h.setNodeName(node.name());
            h.setCommand(MaskUtils.truncate(command, 1000));
            h.setMode(mode.name());
            h.setRiskLevel(risk);
            h.setStatus(status);
            h.setDurationMs(durationMs);
            h.setJobUuid(jobUuid);
            h.setResultSummary(MaskUtils.truncate(result, SUMMARY_MAX));
            h.setCreatedAt(LocalDateTime.now());
            historyMapper.insert(h);
            return h.getId();
        } catch (RuntimeException e) {
            log.warn("保存命令历史失败: {}", e.getMessage());
            return null;
        }
    }

    // ------------------------------------------------------------------ bgapi jobs

    /**
     * @param status SUBMITTED（已提交，等待结果）/ SUCCESS / FAILED / TIMEOUT（本地等待超时，远端可能仍在执行）
     */
    public record JobState(String jobUuid, long nodeId, String nodeName, Long userId, String command, Long historyId,
                           Instant submittedAt, String status, String output, Instant finishedAt) {
    }

    public JobState job(LoginUser user, String jobUuid) {
        JobState state = jobs.getIfPresent(jobUuid);
        if (state == null) {
            throw BizException.notFound("任务不存在或已过期");
        }
        if (!state.userId().equals(user.getId()) && !user.hasPermission("command:history")) {
            throw BizException.forbidden("无权查看该任务");
        }
        if ("SUBMITTED".equals(state.status()) && state.submittedAt().plus(jobTimeout).isBefore(Instant.now())) {
            JobState timeout = new JobState(state.jobUuid(), state.nodeId(), state.nodeName(), state.userId(),
                    state.command(), state.historyId(), state.submittedAt(), "TIMEOUT",
                    "本地等待结果超时（" + jobTimeout.toMinutes() + " 分钟），FreeSWITCH 端可能仍在执行", Instant.now());
            jobs.put(jobUuid, timeout);
            updateHistory(state.historyId(), "TIMEOUT", timeout.output());
            return timeout;
        }
        return state;
    }

    @Override
    public void onBackgroundJob(long nodeId, EslEvent event) {
        String jobUuid = event.jobUuid();
        if (jobUuid == null) {
            return;
        }
        JobState state = jobs.getIfPresent(jobUuid);
        if (state == null) {
            earlyResults.put(jobUuid, event);
            // 双重检查：登记与结果到达几乎同时发生时，由后到的一方处理（处理是幂等的）
            state = jobs.getIfPresent(jobUuid);
            if (state == null) {
                return;
            }
            earlyResults.invalidate(jobUuid);
        }
        if (state.nodeId() != nodeId) {
            return;
        }
        String body = event.body() == null ? "" : event.body();
        boolean ok = !body.startsWith("-ERR") && !body.startsWith("-USAGE");
        String output = MaskUtils.maskAuth(body);
        JobState done = new JobState(jobUuid, nodeId, state.nodeName(), state.userId(), state.command(), state.historyId(),
                state.submittedAt(), ok ? "SUCCESS" : "FAILED", output, Instant.now());
        jobs.put(jobUuid, done);
        // 写库放到虚拟线程，避免阻塞 ESL 事件线程
        Long historyId = state.historyId();
        Thread.ofVirtual().start(() -> updateHistory(historyId, done.status(), output));
    }

    private void updateHistory(Long historyId, String status, String output) {
        if (historyId == null) {
            return;
        }
        try {
            CommandHistoryEntity h = new CommandHistoryEntity();
            h.setId(historyId);
            h.setStatus(status);
            h.setResultSummary(MaskUtils.truncate(output, SUMMARY_MAX));
            historyMapper.updateById(h);
        } catch (RuntimeException e) {
            log.warn("更新命令历史失败: {}", e.getMessage());
        }
    }

    // ------------------------------------------------------------------ history

    public PageResult<CommandHistoryEntity> history(LoginUser user, long page, long size, Long nodeId, String keyword,
                                                    String status, String mode, boolean all) {
        boolean viewAll = all && user.hasPermission("command:history");
        return PageResult.of(historyMapper.selectPage(Page.of(page, size), Wrappers.<CommandHistoryEntity>lambdaQuery()
                .eq(!viewAll, CommandHistoryEntity::getUserId, user.getId())
                .eq(nodeId != null, CommandHistoryEntity::getNodeId, nodeId)
                .eq(StringUtils.hasText(status), CommandHistoryEntity::getStatus, status)
                .eq(StringUtils.hasText(mode), CommandHistoryEntity::getMode, mode)
                .like(StringUtils.hasText(keyword), CommandHistoryEntity::getCommand, keyword)
                .orderByDesc(CommandHistoryEntity::getId)));
    }
}
