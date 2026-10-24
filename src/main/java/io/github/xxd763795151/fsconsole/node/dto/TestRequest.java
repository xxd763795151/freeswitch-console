package io.github.xxd763795151.fsconsole.node.dto;

/**
 * 连接测试参数。传 nodeId 且未填写密码时使用已保存的密码。
 */
public record TestRequest(Long nodeId, String host, Integer port, String password, Integer connectTimeoutMs,
                          Integer commandTimeoutMs) {
}
