package io.github.xxd763795151.fsconsole.esl;

import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.security.LoginUser;
import io.github.xxd763795151.fsconsole.system.setting.Setting;
import io.github.xxd763795151.fsconsole.system.setting.SettingsService;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 服务端命令授权：风险分级 + 功能权限映射 + 关键模块保护 + 二次确认。
 * 控制台原始命令与可视化运行态操作使用同一套分级，避免通过任一入口绕过另一入口的限制。
 */
@Component
public class CommandAuthorizer {

    /** HTTP 428：需要用户二次确认后携带 confirmed=true 重新提交。 */
    public static final int CONFIRM_REQUIRED = 4280;

    /** 卸载 / 重载后平台自身连接或基础命令失效的模块，始终受保护，不受系统设置影响。 */
    static final Set<String> ALWAYS_PROTECTED = Set.of("mod_event_socket", "mod_commands");

    private final SettingsService settings;

    public CommandAuthorizer(SettingsService settings) {
        this.settings = settings;
    }

    /** 风险分级，并叠加关键模块保护（受保护模块的 unload / reload 判定为禁止执行）。 */
    public CommandRisk classify(String commandLine) {
        CommandRisk risk = CommandPolicy.classify(commandLine);
        if (risk.level() != RiskLevel.FORBIDDEN && ("unload".equals(risk.commandName()) || "reload".equals(risk.commandName()))) {
            String module = moduleArgument(commandLine);
            if (module != null && isProtectedModule(module)) {
                return new CommandRisk(risk.commandName(), RiskLevel.FORBIDDEN, risk.permissions(), false,
                        module + " 是受保护的关键模块，禁止卸载或重载（会中断平台连接或核心业务）");
            }
        }
        return risk;
    }

    public boolean isProtectedModule(String module) {
        String m = normalizeModule(module);
        if (ALWAYS_PROTECTED.contains(m)) {
            return true;
        }
        return settings.list(Setting.MODULE_PROTECTED).stream().map(CommandAuthorizer::normalizeModule).anyMatch(m::equals);
    }

    /**
     * 校验通过控制台执行原始命令的权限。
     *
     * @return 风险评估结果
     */
    public CommandRisk authorizeConsole(LoginUser user, String commandLine, String nodeName, boolean confirmed) {
        if (!user.hasPermission("command:execute")) {
            CommandRisk risk = classify(commandLine);
            if (risk.level() == RiskLevel.FORBIDDEN) {
                throw BizException.forbidden("禁止执行：" + risk.reason());
            }
            throw BizException.forbidden("缺少命令执行权限 command:execute");
        }
        return authorize(user, commandLine, nodeName, confirmed);
    }

    /**
     * 可视化运行态操作（Profile / 网关 / 模块 / 注册 / 跟踪等）的授权：按实际下发的命令分级，
     * 要求映射的功能权限，高风险另需 command:dangerous；不要求原始命令权限 command:execute。
     */
    public CommandRisk authorizeOperation(LoginUser user, String commandLine, String nodeName, boolean confirmed) {
        return authorize(user, commandLine, nodeName, confirmed);
    }

    private CommandRisk authorize(LoginUser user, String commandLine, String nodeName, boolean confirmed) {
        CommandRisk risk = classify(commandLine);
        if (risk.level() == RiskLevel.FORBIDDEN) {
            throw BizException.forbidden("禁止执行：" + risk.reason());
        }
        for (String perm : risk.permissions()) {
            if (!user.hasPermission(perm)) {
                throw BizException.forbidden("执行 " + risk.commandName() + " 需要权限 " + perm);
            }
        }
        if (risk.level() == RiskLevel.HIGH && !user.hasPermission("command:dangerous")) {
            throw BizException.forbidden("高风险操作需要权限 command:dangerous（" + risk.reason() + "）");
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

    /** unload / reload [-f] &lt;module&gt; 中的模块名。 */
    static String moduleArgument(String commandLine) {
        String[] t = commandLine.trim().split("\\s+");
        for (int i = 1; i < t.length; i++) {
            if (!t[i].startsWith("-")) {
                return t[i];
            }
        }
        return null;
    }

    /** 统一为小写、去掉路径与 .so / .dll 后缀的模块名。 */
    static String normalizeModule(String module) {
        String m = module.trim().toLowerCase(Locale.ROOT);
        int slash = Math.max(m.lastIndexOf('/'), m.lastIndexOf('\\'));
        if (slash >= 0) {
            m = m.substring(slash + 1);
        }
        if (m.endsWith(".so") || m.endsWith(".dll")) {
            m = m.substring(0, m.lastIndexOf('.'));
        }
        return m;
    }
}
