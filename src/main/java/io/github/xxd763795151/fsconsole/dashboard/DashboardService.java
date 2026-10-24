package io.github.xxd763795151.fsconsole.dashboard;

import io.github.xxd763795151.fsconsole.collector.NodeRuntimeCache;
import io.github.xxd763795151.fsconsole.collector.RuntimeSnapshot;
import io.github.xxd763795151.fsconsole.monitor.MonitorService;
import io.github.xxd763795151.fsconsole.node.dto.NodeInfo;
import io.github.xxd763795151.fsconsole.system.audit.AuditEntity;
import io.github.xxd763795151.fsconsole.system.audit.AuditService;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;

/**
 * 工作台数据汇总。只读取运行态缓存与本地数据库，多用户同时打开不会对 FreeSWITCH 产生额外查询。
 */
@Service
public class DashboardService {

    private static final int RECENT_OPERATIONS = 10;

    private final NodeRuntimeCache runtimeCache;
    private final MonitorService monitorService;
    private final AuditService auditService;

    public DashboardService(NodeRuntimeCache runtimeCache, MonitorService monitorService, AuditService auditService) {
        this.runtimeCache = runtimeCache;
        this.monitorService = monitorService;
        this.auditService = auditService;
    }

    public record NodeRow(long id, String name, String host, int port, boolean enabled, List<Long> groupIds,
                          RuntimeSnapshot runtime) {
    }

    /**
     * @param offline 已启用但当前未在线的节点数
     */
    public record Dashboard(int total, int online, int offline, int disabled, int channels, int calls, int sps,
                            int gatewayTotal, int gatewayAbnormal, List<NodeRow> nodes, MonitorService.Trend trend,
                            List<AuditEntity> recentOperations) {
    }

    /**
     * @param auditNodeId            最近操作按节点过滤，null 表示不过滤
     * @param includeRecentOperations 调用方是否有权查看审计记录；为 false 时 recentOperations 为 null
     */
    public Dashboard overview(List<NodeInfo> nodes, Long auditNodeId, boolean includeRecentOperations) {
        int online = 0;
        int offline = 0;
        int disabled = 0;
        int channels = 0;
        int calls = 0;
        int sps = 0;
        int gatewayTotal = 0;
        int gatewayAbnormal = 0;
        List<NodeRow> rows = new ArrayList<>();
        for (NodeInfo n : nodes) {
            RuntimeSnapshot s = runtimeCache.snapshot(n.id());
            if (!n.enabled()) {
                disabled++;
            } else if (s.online()) {
                online++;
            } else {
                offline++;
            }
            if (s.online()) {
                channels += s.channels() == null ? 0 : s.channels();
                calls += s.calls() == null ? 0 : s.calls();
                sps += s.status() == null || s.status().sps() == null ? 0 : s.status().sps();
                gatewayTotal += s.gatewayTotal();
                gatewayAbnormal += s.gatewayAbnormal();
            }
            rows.add(new NodeRow(n.id(), n.name(), n.host(), n.port(), n.enabled(), n.groupIds(), s));
        }
        List<AuditEntity> recent = includeRecentOperations ? auditService.recent(auditNodeId, RECENT_OPERATIONS) : null;
        MonitorService.Trend trend = monitorService.trend(nodes, MonitorService.Range.H1);
        return new Dashboard(nodes.size(), online, offline, disabled, channels, calls, sps, gatewayTotal,
                gatewayAbnormal, rows, trend, recent);
    }
}
