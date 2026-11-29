package io.github.xxd763795151.fsconsole.esl;

import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.security.LoginUser;
import io.github.xxd763795151.fsconsole.system.setting.SettingMapper;
import io.github.xxd763795151.fsconsole.system.setting.SettingsService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.context.ApplicationEventPublisher;

import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;

class CommandAuthorizerTest {

    private SettingsService settings;
    private CommandAuthorizer authorizer;

    @BeforeEach
    void setUp() {
        settings = new SettingsService(mock(SettingMapper.class), mock(ApplicationEventPublisher.class));
        authorizer = new CommandAuthorizer(settings);
    }

    private static LoginUser user(String... permissions) {
        return new LoginUser(1L, "u", "u", "x", true, false, Set.of(), Set.of(permissions), true, Set.of());
    }

    @ParameterizedTest
    @ValueSource(strings = {"unload mod_event_socket", "reload mod_commands", "unload -f mod_event_socket",
            "reload /usr/lib/freeswitch/mod/mod_event_socket.so", "UNLOAD MOD_SOFIA", "unload mod_dptools"})
    void protectedModulesAreForbidden(String cmd) {
        assertThat(authorizer.classify(cmd).level()).isEqualTo(RiskLevel.FORBIDDEN);
    }

    @Test
    void protectedListIsConfigurableButCoreModulesStayProtected() {
        settings.update(Map.of("module.protected", ""));
        assertThat(authorizer.classify("unload mod_sofia").level()).isEqualTo(RiskLevel.HIGH);
        assertThat(authorizer.classify("unload mod_event_socket").level()).isEqualTo(RiskLevel.FORBIDDEN);
        assertThat(authorizer.classify("load mod_event_socket").level()).isEqualTo(RiskLevel.CHANGE);
        assertThat(authorizer.classify("unload mod_xml_curl").level()).isEqualTo(RiskLevel.HIGH);
    }

    @Test
    void operationDoesNotRequireConsolePermissionButNeedsMappedOnes() {
        LoginUser ops = user("profile:control");
        assertThatThrownBy(() -> authorizer.authorizeOperation(ops, "sofia profile internal rescan", "n", false))
                .isInstanceOf(BizException.class)
                .satisfies(e -> assertThat(((BizException) e).getCode()).isEqualTo(CommandAuthorizer.CONFIRM_REQUIRED));
        assertThat(authorizer.authorizeOperation(ops, "sofia profile internal rescan", "n", true).level())
                .isEqualTo(RiskLevel.CHANGE);
        // 高风险操作另需 command:dangerous
        assertThatThrownBy(() -> authorizer.authorizeOperation(ops, "sofia profile internal restart", "n", true))
                .hasMessageContaining("command:dangerous");
        assertThat(authorizer.authorizeOperation(user("profile:control", "command:dangerous"),
                "sofia profile internal restart", "n", true).level()).isEqualTo(RiskLevel.HIGH);
        // 缺少映射权限
        assertThatThrownBy(() -> authorizer.authorizeOperation(user("gateway:control"), "sofia profile internal rescan", "n", true))
                .hasMessageContaining("profile:control");
    }

    @Test
    void consoleStillRequiresExecutePermissionAndMappedPermission() {
        assertThatThrownBy(() -> authorizer.authorizeConsole(user("profile:control"), "sofia profile internal rescan", "n", true))
                .hasMessageContaining("command:execute");
        assertThatThrownBy(() -> authorizer.authorizeConsole(user("command:execute"), "sofia profile internal rescan", "n", true))
                .hasMessageContaining("profile:control");
        assertThat(authorizer.authorizeConsole(user("command:execute", "profile:control"),
                "sofia profile internal rescan", "n", true).level()).isEqualTo(RiskLevel.CHANGE);
        assertThatThrownBy(() -> authorizer.authorizeConsole(user("command:execute", "module:unload", "command:dangerous"),
                "unload mod_event_socket", "n", true)).hasMessageContaining("受保护");
    }

    @Test
    void moduleNamesAreNormalized() {
        assertThat(CommandAuthorizer.normalizeModule("/usr/lib/freeswitch/mod/MOD_SOFIA.so")).isEqualTo("mod_sofia");
        assertThat(CommandAuthorizer.normalizeModule("C:\\fs\\mod\\mod_sofia.dll")).isEqualTo("mod_sofia");
        assertThat(CommandAuthorizer.moduleArgument("reload -f mod_sofia")).isEqualTo("mod_sofia");
        assertThat(CommandAuthorizer.moduleArgument("unload")).isNull();
    }
}
