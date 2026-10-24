package io.github.xxd763795151.fsconsole.node.dto;

import io.github.xxd763795151.fsconsole.collector.RuntimeSnapshot;
import io.github.xxd763795151.fsconsole.node.entity.NodeConnLogEntity;
import io.github.xxd763795151.fsconsole.system.audit.AuditEntity;

import java.util.List;

/**
 * @param recentOperations 无 audit:view 权限时为 null
 */
public record NodeDetail(NodeInfo node, RuntimeSnapshot runtime, List<AuditEntity> recentOperations,
                         List<NodeConnLogEntity> connLogs) {
}
