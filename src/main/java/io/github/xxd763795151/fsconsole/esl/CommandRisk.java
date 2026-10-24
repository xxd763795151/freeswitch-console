package io.github.xxd763795151.fsconsole.esl;

import java.util.Set;

/**
 * 命令风险评估结果。
 *
 * @param commandName 主命令（小写）
 * @param permissions 除 command:execute 外还需具备的功能权限（与可视化功能共用，防止通过原始命令绕过）
 * @param heavy       是否为较重查询（B 类）
 */
public record CommandRisk(String commandName, RiskLevel level, Set<String> permissions, boolean heavy, String reason) {
}
