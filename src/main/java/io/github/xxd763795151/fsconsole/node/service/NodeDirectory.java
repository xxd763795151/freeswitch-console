package io.github.xxd763795151.fsconsole.node.service;

import io.github.xxd763795151.fsconsole.node.dto.NodeInfo;
import io.github.xxd763795151.fsconsole.node.entity.NodeEntity;
import io.github.xxd763795151.fsconsole.node.entity.NodeGroupEntity;
import io.github.xxd763795151.fsconsole.node.entity.NodeGroupRelEntity;
import io.github.xxd763795151.fsconsole.node.entity.NodeTagRelEntity;
import io.github.xxd763795151.fsconsole.node.mapper.NodeGroupMapper;
import io.github.xxd763795151.fsconsole.node.mapper.NodeGroupRelMapper;
import io.github.xxd763795151.fsconsole.node.mapper.NodeMapper;
import io.github.xxd763795151.fsconsole.node.mapper.NodeTagMapper;
import io.github.xxd763795151.fsconsole.node.mapper.NodeTagRelMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.boot.sql.init.dependency.DependsOnDatabaseInitialization;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * 节点与分组配置的内存快照。节点配置变更后由 NodeService 调用 reload()，
 * 其他模块（工作台、权限范围过滤、采集）读取快照，不重复查询数据库。
 */
@Component
@DependsOnDatabaseInitialization
public class NodeDirectory {

    private static final Logger log = LoggerFactory.getLogger(NodeDirectory.class);

    private final NodeMapper nodeMapper;
    private final NodeGroupMapper groupMapper;
    private final NodeGroupRelMapper groupRelMapper;
    private final NodeTagMapper tagMapper;
    private final NodeTagRelMapper tagRelMapper;

    private volatile Map<Long, NodeInfo> nodes = Map.of();
    private volatile Map<Long, NodeGroupEntity> groups = Map.of();

    public NodeDirectory(NodeMapper nodeMapper, NodeGroupMapper groupMapper, NodeGroupRelMapper groupRelMapper,
                         NodeTagMapper tagMapper, NodeTagRelMapper tagRelMapper) {
        this.nodeMapper = nodeMapper;
        this.groupMapper = groupMapper;
        this.groupRelMapper = groupRelMapper;
        this.tagMapper = tagMapper;
        this.tagRelMapper = tagRelMapper;
        reload();
    }

    public final synchronized void reload() {
        try {
            Map<Long, List<Long>> groupIds = new HashMap<>();
            for (NodeGroupRelEntity rel : groupRelMapper.selectList(null)) {
                groupIds.computeIfAbsent(rel.getNodeId(), k -> new ArrayList<>()).add(rel.getGroupId());
            }
            Map<Long, String> tagNames = new HashMap<>();
            tagMapper.selectList(null).forEach(t -> tagNames.put(t.getId(), t.getName()));
            Map<Long, List<String>> tags = new HashMap<>();
            for (NodeTagRelEntity rel : tagRelMapper.selectList(null)) {
                String name = tagNames.get(rel.getTagId());
                if (name != null) {
                    tags.computeIfAbsent(rel.getNodeId(), k -> new ArrayList<>()).add(name);
                }
            }
            Map<Long, NodeInfo> newNodes = new LinkedHashMap<>();
            nodeMapper.selectList(null).stream()
                    .sorted(Comparator.comparing(NodeEntity::getId))
                    .forEach(n -> newNodes.put(n.getId(), new NodeInfo(n.getId(), n.getName(), n.getDescription(),
                            n.getHost(), n.getPort(), Boolean.TRUE.equals(n.getEnabled()), n.getConnectTimeoutMs(),
                            n.getCommandTimeoutMs(), List.copyOf(groupIds.getOrDefault(n.getId(), List.of())),
                            List.copyOf(tags.getOrDefault(n.getId(), List.of())), n.getCreatedAt(), n.getUpdatedAt())));
            Map<Long, NodeGroupEntity> newGroups = new LinkedHashMap<>();
            groupMapper.selectList(null).stream()
                    .sorted(Comparator.comparing(NodeGroupEntity::getId))
                    .forEach(g -> newGroups.put(g.getId(), g));
            this.nodes = Map.copyOf(newNodes);
            this.groups = Map.copyOf(newGroups);
        } catch (RuntimeException e) {
            log.error("加载节点配置失败: {}", e.getMessage());
        }
    }

    public Optional<NodeInfo> find(long nodeId) {
        return Optional.ofNullable(nodes.get(nodeId));
    }

    public String nameOf(long nodeId) {
        NodeInfo info = nodes.get(nodeId);
        return info == null ? "#" + nodeId : info.name();
    }

    /** 按 id 升序。 */
    public List<NodeInfo> all() {
        return nodes.values().stream().sorted(Comparator.comparingLong(NodeInfo::id)).toList();
    }

    public List<NodeInfo> byIds(Collection<Long> ids) {
        return ids.stream().map(nodes::get).filter(java.util.Objects::nonNull)
                .sorted(Comparator.comparingLong(NodeInfo::id)).toList();
    }

    public List<NodeGroupEntity> groups() {
        return groups.values().stream().sorted(Comparator.comparing(NodeGroupEntity::getId)).toList();
    }

    public Optional<NodeGroupEntity> group(long groupId) {
        return Optional.ofNullable(groups.get(groupId));
    }

    public List<Long> nodeIdsInGroup(long groupId) {
        return nodes.values().stream().filter(n -> n.groupIds().contains(groupId)).map(NodeInfo::id).sorted().toList();
    }
}
