package io.github.xxd763795151.fsconsole.node.dto;

/**
 * 节点配置变更。connectionChanged 表示主机、端口、密码、超时或启用状态发生变化，需要重建 ESL 连接。
 */
public record NodeChangedEvent(long nodeId, Kind kind, boolean connectionChanged) {

    public enum Kind { CREATED, UPDATED, DELETED }
}
