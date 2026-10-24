package io.github.xxd763795151.fsconsole.node.dto;

import java.util.List;

/**
 * 新增 / 编辑节点。password 为空表示保持原密码（仅编辑时允许）。
 */
public record NodeRequest(String name, String description, String host, Integer port, String password,
                          Boolean enabled, Integer connectTimeoutMs, Integer commandTimeoutMs,
                          List<Long> groupIds, List<String> tags) {
}
