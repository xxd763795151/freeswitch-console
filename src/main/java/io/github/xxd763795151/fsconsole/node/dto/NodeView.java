package io.github.xxd763795151.fsconsole.node.dto;

import io.github.xxd763795151.fsconsole.collector.RuntimeSnapshot;

/**
 * 节点列表行：配置 + 运行态缓存。
 */
public record NodeView(NodeInfo node, RuntimeSnapshot runtime) {
}
