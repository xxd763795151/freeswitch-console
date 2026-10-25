package io.github.xxd763795151.fsconsole.task;

import java.util.List;

/**
 * 批量运维操作类型。permissions 为创建该类任务所需的功能权限（另需 task:execute）；
 * COMMAND / RELOADXML 的风险等级按实际命令判定，状态变更类还需 task:change。
 */
public enum OpsType {
    STATUS("批量查询状态", List.of("node:view")),
    VERSION("批量查询版本", List.of("node:view")),
    MODULES("批量查询模块", List.of("module:view")),
    SOFIA_STATUS("批量查询 Sofia 状态", List.of("profile:view")),
    REFRESH("批量刷新状态", List.of("node:view")),
    HEALTH_CHECK("健康检查", List.of("diagnose:run")),
    RELOADXML("批量 reloadxml", List.of()),
    COMMAND("批量执行授权命令", List.of("command:execute"));

    private final String label;
    private final List<String> permissions;

    OpsType(String label, List<String> permissions) {
        this.label = label;
        this.permissions = permissions;
    }

    public String label() {
        return label;
    }

    public List<String> permissions() {
        return permissions;
    }
}
