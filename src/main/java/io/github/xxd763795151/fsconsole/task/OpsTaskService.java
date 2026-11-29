package io.github.xxd763795151.fsconsole.task;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.MaskUtils;
import io.github.xxd763795151.fsconsole.common.PageResult;
import io.github.xxd763795151.fsconsole.common.Validators;
import io.github.xxd763795151.fsconsole.common.WebUtils;
import io.github.xxd763795151.fsconsole.esl.CommandAuthorizer;
import io.github.xxd763795151.fsconsole.esl.CommandRisk;
import io.github.xxd763795151.fsconsole.esl.RiskLevel;
import io.github.xxd763795151.fsconsole.node.dto.NodeInfo;
import io.github.xxd763795151.fsconsole.security.LoginUser;
import io.github.xxd763795151.fsconsole.system.audit.AuditContext;
import io.github.xxd763795151.fsconsole.system.audit.Audited;
import io.github.xxd763795151.fsconsole.system.setting.Setting;
import io.github.xxd763795151.fsconsole.system.setting.SettingsService;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * 运维任务（批量任务 / 健康检查）的创建、查询与取消。创建时完成全部授权与确认，
 * 执行由 {@link OpsTaskExecutor} 异步进行；任务与各节点结果持久化，用于任务中心查看。
 */
@Service
public class OpsTaskService {

    private final OpsTaskMapper taskMapper;
    private final OpsTaskItemMapper itemMapper;
    private final OpsTaskExecutor executor;
    private final CommandAuthorizer authorizer;
    private final SettingsService settings;
    private final TransactionTemplate tx;

    public OpsTaskService(OpsTaskMapper taskMapper, OpsTaskItemMapper itemMapper, OpsTaskExecutor executor,
                          CommandAuthorizer authorizer, SettingsService settings, TransactionTemplate tx) {
        this.taskMapper = taskMapper;
        this.itemMapper = itemMapper;
        this.executor = executor;
        this.authorizer = authorizer;
        this.settings = settings;
        this.tx = tx;
    }

    /**
     * @param stopOnFailure 某节点失败后不再下发后续节点；高风险命令强制开启
     * @param maxConcurrency 本任务最大并发节点数（不超过系统设置；高风险命令强制为 1）
     */
    public record CreateRequest(OpsType op, String command, String requestId, Boolean stopOnFailure,
                                Integer maxConcurrency, boolean confirmed) {
    }

    public record TaskView(long id, String opType, String opLabel, String title, String command, String riskLevel,
                           String status, String statusNote, boolean cancelRequested, boolean stopOnFailure,
                           int totalCount, int successCount, int failedCount, int cancelledCount, int maxConcurrency,
                           int timeoutSec, Long userId, String username, LocalDateTime createdAt,
                           LocalDateTime startedAt, LocalDateTime finishedAt) {
    }

    public record ItemView(long id, long nodeId, String nodeName, int seq, String status, String resultType,
                           String resultSummary, boolean truncated, String errorMsg, int commandCount,
                           LocalDateTime startedAt, LocalDateTime finishedAt, Long durationMs) {
    }

    /**
     * @param hiddenItems 不在当前用户节点范围内、未展示的节点数
     */
    public record TaskDetail(TaskView task, List<ItemView> items, int hiddenItems) {
    }

    public record ItemDetail(ItemView item, String resultText) {
    }

    public record OpTypeView(String op, String label, List<String> permissions) {
    }

    public record TaskQuery(long page, long size, String status, String op, boolean mine) {
    }

    public List<OpTypeView> types() {
        List<OpTypeView> list = new ArrayList<>();
        for (OpsType t : OpsType.values()) {
            list.add(new OpTypeView(t.name(), t.label(), t.permissions()));
        }
        return list;
    }

    // ------------------------------------------------------------------ create

    @Audited(value = "OPS_TASK_CREATE", detail = "#req.op() + ' ' + (#req.command() == null ? '' : #req.command())")
    public TaskView create(LoginUser user, List<NodeInfo> targets, CreateRequest req) {
        if (req == null || req.op() == null) {
            throw BizException.badRequest("请选择操作类型");
        }
        String requestId = Validators.requestId(req.requestId());
        OpsTaskEntity existing = taskMapper.selectOne(Wrappers.<OpsTaskEntity>lambdaQuery()
                .eq(OpsTaskEntity::getRequestId, requestId));
        if (existing != null) {
            if (!existing.getUserId().equals(user.getId())) {
                throw BizException.conflict("请求标识冲突，请刷新后重试");
            }
            AuditContext.result("重复提交，返回已有任务 #" + existing.getId());
            return view(existing);
        }
        OpsType op = req.op();
        for (String perm : op.permissions()) {
            if (!user.hasPermission(perm)) {
                throw BizException.forbidden(op.label() + " 需要权限 " + perm);
            }
        }
        List<NodeInfo> nodes = targets.stream().filter(NodeInfo::enabled).toList();
        if (nodes.isEmpty()) {
            throw BizException.badRequest("没有可执行的目标节点（未选择节点或节点均已禁用）");
        }
        int maxNodes = settings.intValue(Setting.TASK_MAX_NODES);
        if (nodes.size() > maxNodes) {
            throw BizException.badRequest("单个任务最多 " + maxNodes + " 个节点，当前 " + nodes.size() + " 个");
        }
        String nodeLabel = nodeLabel(nodes);

        String command = null;
        RiskLevel risk = RiskLevel.READ;
        boolean heavy = op == OpsType.MODULES;
        if (op == OpsType.COMMAND || op == OpsType.RELOADXML) {
            command = op == OpsType.RELOADXML ? "reloadxml" : normalizeCommand(req.command());
            CommandRisk classified = authorizer.classify(command);
            if (classified.level().requiresConfirm() && !user.hasPermission("task:change")) {
                throw BizException.forbidden("批量执行状态变更命令需要权限 task:change");
            }
            CommandRisk authorized = op == OpsType.COMMAND
                    ? authorizer.authorizeConsole(user, command, nodeLabel, req.confirmed())
                    : authorizer.authorizeOperation(user, command, nodeLabel, req.confirmed());
            risk = authorized.level();
            heavy = authorized.heavy();
        }
        if (executor.activeCount() >= settings.intValue(Setting.TASK_MAX_ACTIVE)) {
            throw new BizException(HttpStatus.TOO_MANY_REQUESTS, "同时执行的任务已达上限，请稍后再试");
        }
        int concurrency = Math.min(settings.intValue(Setting.TASK_MAX_CONCURRENT_NODES),
                req.maxConcurrency() == null || req.maxConcurrency() < 1 ? Integer.MAX_VALUE : req.maxConcurrency());
        boolean stopOnFailure = Boolean.TRUE.equals(req.stopOnFailure());
        if (risk == RiskLevel.HIGH) {
            // 高风险批量操作逐节点串行，失败即停
            concurrency = 1;
            stopOnFailure = true;
        }

        OpsTaskEntity task = new OpsTaskEntity();
        task.setRequestId(requestId);
        task.setOpType(op.name());
        task.setTitle(MaskUtils.truncate(op.label() + "（" + nodes.size() + " 个节点）"
                + (op == OpsType.COMMAND ? "：" + MaskUtils.maskAuth(command) : ""), 200));
        task.setCommand(command == null ? null : MaskUtils.truncate(MaskUtils.maskAuth(command), 1000));
        task.setRiskLevel(risk.name());
        task.setStatus(OpsTaskStatus.PENDING.name());
        task.setCancelRequested(false);
        task.setStopOnFailure(stopOnFailure);
        task.setTotalCount(nodes.size());
        task.setSuccessCount(0);
        task.setFailedCount(0);
        task.setCancelledCount(0);
        task.setMaxConcurrency(concurrency);
        task.setTimeoutSec(settings.intValue(Setting.TASK_TIMEOUT_SEC));
        task.setUserId(user.getId());
        task.setUsername(user.getUsername());
        task.setClientIp(WebUtils.clientIp());
        task.setCreatedAt(LocalDateTime.now());
        task.setUpdatedAt(LocalDateTime.now());
        List<OpsTaskItemEntity> items = new ArrayList<>();
        try {
            tx.executeWithoutResult(s -> {
                taskMapper.insert(task);
                int seq = 0;
                for (NodeInfo n : nodes) {
                    OpsTaskItemEntity item = new OpsTaskItemEntity();
                    item.setTaskId(task.getId());
                    item.setNodeId(n.id());
                    item.setNodeName(n.name());
                    item.setSeq(seq++);
                    item.setStatus(OpsItemStatus.PENDING.name());
                    item.setTruncated(false);
                    item.setCommandCount(0);
                    item.setUpdatedAt(LocalDateTime.now());
                    itemMapper.insert(item);
                    items.add(item);
                }
            });
        } catch (DuplicateKeyException e) {
            throw BizException.conflict("请求重复提交，请刷新任务列表");
        }
        AuditContext.target("#" + task.getId() + " " + task.getTitle());
        AuditContext.result("已创建任务，" + nodes.size() + " 个节点");
        executor.submit(task, items, new OpsOperations.Spec(op, command, risk, heavy));
        return view(task);
    }

    /** 批量命令只用 api 执行；去掉 fs_cli 风格的 api 前缀，拒绝 bgapi。 */
    private static String normalizeCommand(String raw) {
        if (!StringUtils.hasText(raw)) {
            throw BizException.badRequest("命令不能为空");
        }
        String c = raw.trim();
        String lower = c.toLowerCase(Locale.ROOT);
        if (lower.startsWith("bgapi ")) {
            throw BizException.badRequest("批量任务只支持 api 方式执行");
        }
        if (lower.startsWith("api ")) {
            c = c.substring(4).trim();
        }
        if (c.length() > 1000) {
            throw BizException.badRequest("命令长度不能超过 1000");
        }
        return c;
    }

    private static String nodeLabel(List<NodeInfo> nodes) {
        String names = nodes.stream().limit(5).map(NodeInfo::name).collect(Collectors.joining("、"));
        return nodes.size() + " 个节点（" + names + (nodes.size() > 5 ? " 等" : "") + "）";
    }

    // ------------------------------------------------------------------ query

    /** accessible 为 null 表示可访问全部节点；否则只返回涉及授权节点的任务。 */
    public PageResult<TaskView> list(LoginUser user, TaskQuery q, Set<Long> accessible) {
        LambdaQueryWrapper<OpsTaskEntity> w = Wrappers.<OpsTaskEntity>lambdaQuery()
                .eq(StringUtils.hasText(q.status()), OpsTaskEntity::getStatus, q.status())
                .eq(StringUtils.hasText(q.op()), OpsTaskEntity::getOpType, q.op())
                .eq(q.mine(), OpsTaskEntity::getUserId, user.getId())
                .orderByDesc(OpsTaskEntity::getId);
        if (accessible != null) {
            if (accessible.isEmpty()) {
                w.eq(OpsTaskEntity::getUserId, user.getId());
            } else {
                String ids = accessible.stream().map(String::valueOf).collect(Collectors.joining(","));
                w.and(x -> x.eq(OpsTaskEntity::getUserId, user.getId()).or()
                        .inSql(OpsTaskEntity::getId, "SELECT task_id FROM fs_ops_task_item WHERE node_id IN (" + ids + ")"));
            }
        }
        return PageResult.of(taskMapper.selectPage(Page.of(q.page(), Math.min(q.size(), 100)), w), this::view);
    }

    public TaskDetail detail(LoginUser user, long id, Set<Long> accessible) {
        OpsTaskEntity task = load(id);
        List<OpsTaskItemEntity> items = itemMapper.selectList(Wrappers.<OpsTaskItemEntity>lambdaQuery()
                .eq(OpsTaskItemEntity::getTaskId, id).orderByAsc(OpsTaskItemEntity::getSeq));
        List<ItemView> visible = items.stream().filter(i -> accessible == null || accessible.contains(i.getNodeId()))
                .map(OpsTaskService::itemView).toList();
        if (visible.isEmpty() && !task.getUserId().equals(user.getId())) {
            throw BizException.forbidden("无权查看该任务");
        }
        return new TaskDetail(view(task), visible, items.size() - visible.size());
    }

    public ItemDetail item(LoginUser user, long taskId, long itemId, Set<Long> accessible) {
        OpsTaskItemEntity item = itemMapper.selectById(itemId);
        if (item == null || item.getTaskId() != taskId) {
            throw BizException.notFound("任务项不存在");
        }
        if (accessible != null && !accessible.contains(item.getNodeId())) {
            throw BizException.forbidden("无权查看该节点的执行结果");
        }
        return new ItemDetail(itemView(item), item.getResultText());
    }

    // ------------------------------------------------------------------ cancel

    @Audited(value = "OPS_TASK_CANCEL", target = "'#' + #id")
    public TaskView cancel(LoginUser user, long id, Set<Long> accessible) {
        OpsTaskEntity task = load(id);
        boolean owner = task.getUserId().equals(user.getId());
        if (!owner && accessible != null) {
            List<OpsTaskItemEntity> items = itemMapper.selectList(Wrappers.<OpsTaskItemEntity>lambdaQuery()
                    .eq(OpsTaskItemEntity::getTaskId, id));
            if (items.stream().anyMatch(i -> !accessible.contains(i.getNodeId()))) {
                throw BizException.forbidden("只能取消自己创建的任务，或目标节点均在授权范围内的任务");
            }
        }
        if (!executor.cancel(id)) {
            throw BizException.conflict("任务已结束，无需取消");
        }
        AuditContext.result("已请求取消：未下发的节点不再执行，已下发的命令不能撤回");
        return view(load(id));
    }

    // ------------------------------------------------------------------ views

    private OpsTaskEntity load(long id) {
        OpsTaskEntity task = taskMapper.selectById(id);
        if (task == null) {
            throw BizException.notFound("任务不存在");
        }
        return task;
    }

    TaskView view(OpsTaskEntity t) {
        String label;
        try {
            label = OpsType.valueOf(t.getOpType()).label();
        } catch (IllegalArgumentException e) {
            label = t.getOpType();
        }
        return new TaskView(t.getId(), t.getOpType(), label, t.getTitle(), t.getCommand(), t.getRiskLevel(), t.getStatus(),
                t.getStatusNote(), Boolean.TRUE.equals(t.getCancelRequested()), Boolean.TRUE.equals(t.getStopOnFailure()),
                nz(t.getTotalCount()), nz(t.getSuccessCount()), nz(t.getFailedCount()), nz(t.getCancelledCount()),
                nz(t.getMaxConcurrency()), nz(t.getTimeoutSec()), t.getUserId(), t.getUsername(), t.getCreatedAt(),
                t.getStartedAt(), t.getFinishedAt());
    }

    static ItemView itemView(OpsTaskItemEntity i) {
        return new ItemView(i.getId(), i.getNodeId(), i.getNodeName(), nz(i.getSeq()), i.getStatus(), i.getResultType(),
                i.getResultSummary(), Boolean.TRUE.equals(i.getTruncated()), i.getErrorMsg(), nz(i.getCommandCount()),
                i.getStartedAt(), i.getFinishedAt(), i.getDurationMs());
    }

    private static int nz(Integer v) {
        return v == null ? 0 : v;
    }
}
