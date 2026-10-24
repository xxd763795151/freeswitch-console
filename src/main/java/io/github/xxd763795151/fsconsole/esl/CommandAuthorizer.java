package io.github.xxd763795151.fsconsole.esl;

import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.security.LoginUser;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 服务端命令授权：风险分级 + 功能权限映射 + 二次确认。
 */
@Component
public class CommandAuthorizer {

    /** HTTP 428：需要用户二次确认后携带 confirmed=true 重新提交。 */
    public static final int CONFIRM_REQUIRED = 4280;

    /**
     * 校验通过控制台执行原始命令的权限。
     *
     * @return 风险评估结果
     */
    public CommandRisk authorizeConsole(LoginUser user, String commandLine, String nodeName, boolean confirmed) {
        CommandRisk risk = CommandPolicy.classify(commandLine);
        if (risk.level() == RiskLevel.FORBIDDEN) {
            throw BizException.forbidden("禁止执行：" + risk.reason());
        }
        if (!user.hasPermission("command:execute")) {
            throw BizException.forbidden("缺少命令执行权限 command:execute");
        }
        for (String perm : risk.permissions()) {
            if (!user.hasPermission(perm)) {
                throw BizException.forbidden("执行 " + risk.commandName() + " 需要权限 " + perm);
            }
        }
        if (risk.level() == RiskLevel.HIGH && !user.hasPermission("command:dangerous")) {
            throw BizException.forbidden("高风险命令需要权限 command:dangerous（" + risk.reason() + "）");
        }
        if (risk.level().requiresConfirm() && !confirmed) {
            throw confirmRequired(nodeName, commandLine, risk.level(), risk.reason());
        }
        return risk;
    }

    /** 可视化操作的二次确认（权限已由接口注解校验）。 */
    public void requireConfirmed(boolean confirmed, String nodeName, String operation, RiskLevel level, String reason) {
        if (!confirmed) {
            throw confirmRequired(nodeName, operation, level, reason);
        }
    }

    private static BizException confirmRequired(String nodeName, String operation, RiskLevel level, String reason) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("node", nodeName);
        data.put("operation", operation);
        data.put("riskLevel", level.name());
        data.put("riskLabel", level.label());
        data.put("reason", reason);
        return new BizException(HttpStatus.PRECONDITION_REQUIRED, CONFIRM_REQUIRED, "该操作需要二次确认", data);
    }
}
