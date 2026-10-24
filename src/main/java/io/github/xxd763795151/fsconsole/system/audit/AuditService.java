package io.github.xxd763795151.fsconsole.system.audit;

import com.baomidou.mybatisplus.core.conditions.query.LambdaQueryWrapper;
import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.github.xxd763795151.fsconsole.common.MaskUtils;
import io.github.xxd763795151.fsconsole.common.PageResult;
import io.github.xxd763795151.fsconsole.common.WebUtils;
import io.github.xxd763795151.fsconsole.node.entity.NodeEntity;
import io.github.xxd763795151.fsconsole.node.mapper.NodeMapper;
import io.github.xxd763795151.fsconsole.security.LoginUser;
import io.github.xxd763795151.fsconsole.security.SecurityUtils;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 操作审计。审计同步写库（不经过监控写入队列），写库失败时写入独立的审计回退日志，不静默丢失。
 */
@Service
public class AuditService {

    private static final Logger log = LoggerFactory.getLogger(AuditService.class);
    /** 数据库不可用时的回退记录，见 logback 配置中的 AUDIT_FALLBACK。 */
    private static final Logger fallback = LoggerFactory.getLogger("fsconsole.audit.fallback");

    private final AuditMapper mapper;
    private final NodeMapper nodeMapper;

    public AuditService(AuditMapper mapper, NodeMapper nodeMapper) {
        this.mapper = mapper;
        this.nodeMapper = nodeMapper;
    }

    public void record(String opType, Long nodeId, String target, String detail, boolean success,
                       String result, long durationMs) {
        AuditEntity entity = new AuditEntity();
        LoginUser user = SecurityUtils.currentUserOptional().orElse(null);
        if (user != null) {
            entity.setUserId(user.getId());
            entity.setUsername(user.getUsername());
        }
        record(entity, opType, nodeId, target, detail, success, result, durationMs);
    }

    /** 异步完成的操作（例如终端测试结束）没有登录上下文，以发起人身份记录。 */
    public void recordFor(Long userId, String username, String opType, Long nodeId, String target, String detail,
                          boolean success, String result, long durationMs) {
        AuditEntity entity = new AuditEntity();
        entity.setUserId(userId);
        entity.setUsername(MaskUtils.truncate(username, 64));
        record(entity, opType, nodeId, target, detail, success, result, durationMs);
    }

    /** 未登录场景（例如登录失败）指定用户名。 */
    public void recordAs(String username, String opType, String detail, boolean success, String result) {
        AuditEntity entity = new AuditEntity();
        entity.setUsername(MaskUtils.truncate(username, 64));
        record(entity, opType, null, null, detail, success, result, 0);
    }

    private void record(AuditEntity entity, String opType, Long nodeId, String target, String detail,
                        boolean success, String result, long durationMs) {
        entity.setClientIp(WebUtils.clientIp());
        entity.setOpType(opType);
        entity.setNodeId(nodeId);
        entity.setTarget(MaskUtils.truncate(target, 255));
        entity.setDetail(MaskUtils.truncate(MaskUtils.maskAuth(detail), 2000));
        entity.setSuccess(success);
        entity.setResultMsg(MaskUtils.truncate(MaskUtils.maskAuth(result), 1000));
        entity.setDurationMs(durationMs);
        entity.setCreatedAt(LocalDateTime.now());
        try {
            if (nodeId != null) {
                NodeEntity node = nodeMapper.selectById(nodeId);
                entity.setNodeName(node == null ? null : node.getName());
            }
            mapper.insert(entity);
        } catch (RuntimeException e) {
            log.error("审计写库失败，已写入回退日志: {}", e.getMessage());
            fallback.error("user={} ip={} type={} node={} target={} success={} result={} detail={}",
                    entity.getUsername(), entity.getClientIp(), opType, nodeId, entity.getTarget(), success,
                    entity.getResultMsg(), entity.getDetail());
        }
    }

    public PageResult<AuditEntity> page(AuditQuery q) {
        LambdaQueryWrapper<AuditEntity> w = Wrappers.<AuditEntity>lambdaQuery()
                .eq(StringUtils.hasText(q.opType()), AuditEntity::getOpType, q.opType())
                .eq(q.nodeId() != null, AuditEntity::getNodeId, q.nodeId())
                .eq(q.success() != null, AuditEntity::getSuccess, q.success())
                .like(StringUtils.hasText(q.username()), AuditEntity::getUsername, q.username())
                .like(StringUtils.hasText(q.keyword()), AuditEntity::getTarget, q.keyword())
                .ge(q.from() != null, AuditEntity::getCreatedAt, q.from())
                .le(q.to() != null, AuditEntity::getCreatedAt, q.to())
                .orderByDesc(AuditEntity::getId);
        return PageResult.of(mapper.selectPage(Page.of(q.page(), q.size()), w));
    }

    public List<AuditEntity> recent(Long nodeId, int limit) {
        return mapper.selectPage(Page.of(1, limit, false), Wrappers.<AuditEntity>lambdaQuery()
                .eq(nodeId != null, AuditEntity::getNodeId, nodeId)
                .orderByDesc(AuditEntity::getId)).getRecords();
    }

    public List<String> opTypes() {
        return mapper.selectObjs(Wrappers.<AuditEntity>query().select("DISTINCT op_type").orderByAsc("op_type"))
                .stream().map(String::valueOf).toList();
    }

    public record AuditQuery(long page, long size, String opType, Long nodeId, Boolean success, String username,
                             String keyword, LocalDateTime from, LocalDateTime to) {
    }
}
