package io.github.xxd763795151.fsconsole.node.dto;

import java.time.LocalDateTime;
import java.util.List;

/**
 * 节点配置快照（不含密码）。
 */
public record NodeInfo(long id, String name, String description, String host, int port, boolean enabled,
                       int connectTimeoutMs, int commandTimeoutMs, List<Long> groupIds, List<String> tags,
                       LocalDateTime createdAt, LocalDateTime updatedAt) {

    public String address() {
        return host + ":" + port;
    }
}
