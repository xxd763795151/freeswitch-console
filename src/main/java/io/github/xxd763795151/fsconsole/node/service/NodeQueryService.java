package io.github.xxd763795151.fsconsole.node.service;

import com.baomidou.mybatisplus.core.toolkit.Wrappers;
import com.baomidou.mybatisplus.extension.plugins.pagination.Page;
import io.github.xxd763795151.fsconsole.collector.NodeRuntimeCache;
import io.github.xxd763795151.fsconsole.node.dto.NodeDetail;
import io.github.xxd763795151.fsconsole.node.dto.NodeInfo;
import io.github.xxd763795151.fsconsole.node.dto.NodeView;
import io.github.xxd763795151.fsconsole.node.entity.NodeConnLogEntity;
import io.github.xxd763795151.fsconsole.node.mapper.NodeConnLogMapper;
import io.github.xxd763795151.fsconsole.system.audit.AuditEntity;
import io.github.xxd763795151.fsconsole.system.audit.AuditService;
import org.springframework.stereotype.Service;
import org.springframework.util.StringUtils;

import java.util.Comparator;
import java.util.List;
import java.util.Locale;

/**
 * 节点查询：配置 + 运行态缓存（不实时查询 FreeSWITCH）。
 * 与 NodeService 分开，是因为运行态缓存经 ESL 连接层间接依赖 NodeService，放在一起会形成构造器循环依赖。
 */
@Service
public class NodeQueryService {

    private static final int DETAIL_CONN_LOGS = 20;
    private static final int MAX_CONN_LOGS = 500;
    private static final int RECENT_OPERATIONS = 10;

    private final NodeRuntimeCache runtimeCache;
    private final NodeConnLogMapper connLogMapper;
    private final AuditService auditService;

    public NodeQueryService(NodeRuntimeCache runtimeCache, NodeConnLogMapper connLogMapper, AuditService auditService) {
        this.runtimeCache = runtimeCache;
        this.connLogMapper = connLogMapper;
        this.auditService = auditService;
    }

    /**
     * @param status 连接状态名，或 ONLINE_ONLY / OFFLINE_ONLY；为空表示不过滤
     * @param sort   name / host / channels / calls / uptime / state，其他值按 id 排序
     */
    public List<NodeView> list(List<NodeInfo> nodes, String keyword, String status, String tag, String sort,
                               String order) {
        String kw = keyword == null ? null : keyword.trim().toLowerCase(Locale.ROOT);
        return nodes.stream()
                .filter(n -> !StringUtils.hasText(kw) || n.name().toLowerCase(Locale.ROOT).contains(kw)
                        || n.host().toLowerCase(Locale.ROOT).contains(kw)
                        || n.description() != null && n.description().toLowerCase(Locale.ROOT).contains(kw))
                .filter(n -> !StringUtils.hasText(tag) || n.tags().contains(tag))
                .map(this::view)
                .filter(v -> !StringUtils.hasText(status) || status.equalsIgnoreCase(v.runtime().connection().state().name())
                        || "ONLINE_ONLY".equalsIgnoreCase(status) && v.runtime().online()
                        || "OFFLINE_ONLY".equalsIgnoreCase(status) && !v.runtime().online())
                .sorted(comparator(sort, order))
                .toList();
    }

    private static Comparator<NodeView> comparator(String sort, String order) {
        Comparator<NodeView> c = switch (sort == null ? "id" : sort) {
            case "name" -> Comparator.comparing(v -> v.node().name());
            case "host" -> Comparator.comparing(v -> v.node().host());
            case "channels" -> Comparator.comparing(v -> v.runtime().channels() == null ? -1 : v.runtime().channels());
            case "calls" -> Comparator.comparing(v -> v.runtime().calls() == null ? -1 : v.runtime().calls());
            case "uptime" -> Comparator.comparing(v -> v.runtime().status() == null || v.runtime().status().uptimeSeconds() == null
                    ? -1L : v.runtime().status().uptimeSeconds());
            case "state" -> Comparator.comparing(v -> v.runtime().connection().state().ordinal());
            default -> Comparator.comparingLong(v -> v.node().id());
        };
        return "desc".equalsIgnoreCase(order) ? c.reversed() : c;
    }

    private NodeView view(NodeInfo n) {
        return new NodeView(n, runtimeCache.snapshot(n.id()));
    }

    /**
     * @param includeRecentOperations 调用方是否有权查看审计记录；为 false 时 recentOperations 为 null
     */
    public NodeDetail detail(NodeInfo node, boolean includeRecentOperations) {
        List<AuditEntity> recentOps = includeRecentOperations ? auditService.recent(node.id(), RECENT_OPERATIONS) : null;
        return new NodeDetail(node, runtimeCache.snapshot(node.id()), recentOps, connLogs(node.id(), DETAIL_CONN_LOGS));
    }

    /** 最近的连接日志（新的在前），最多返回 500 条。 */
    public List<NodeConnLogEntity> connLogs(long nodeId, int limit) {
        return connLogMapper.selectPage(Page.of(1, Math.min(limit, MAX_CONN_LOGS), false),
                Wrappers.<NodeConnLogEntity>lambdaQuery().eq(NodeConnLogEntity::getNodeId, nodeId)
                        .orderByDesc(NodeConnLogEntity::getId)).getRecords();
    }
}
