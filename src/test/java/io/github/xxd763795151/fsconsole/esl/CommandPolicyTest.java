package io.github.xxd763795151.fsconsole.esl;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import static org.assertj.core.api.Assertions.assertThat;

class CommandPolicyTest {

    @ParameterizedTest
    @ValueSource(strings = {"status", "version", "show channels count", "show calls count", "sofia status",
            "sofia xmlstatus gateway", "uuid_dump 3f2a", "uuid_getvar x y", "fsctl last_sps", "fsctl max_sessions",
            "hostname", "  STATUS  "})
    void readCommands(String cmd) {
        assertThat(CommandPolicy.classify(cmd).level()).isEqualTo(RiskLevel.READ);
    }

    @ParameterizedTest
    @ValueSource(strings = {"system ls", "bg_system rm -rf /", "spawn x", "lua x.lua", "luarun x.lua", "perl x",
            "python x", "jsrun x", "eval ${system ls}", "expand system ls", "sched_api +1 none system ls",
            "xml_wrap system ls", "json {}", "bgapi status", "status ${uptime}", "status\nexit", "uuid_setvar u v $${x}"})
    void forbiddenCommands(String cmd) {
        assertThat(CommandPolicy.classify(cmd).level()).isEqualTo(RiskLevel.FORBIDDEN);
    }

    @Test
    void changeCommandsMapToFeaturePermissions() {
        assertThat(CommandPolicy.classify("uuid_kill abc").level()).isEqualTo(RiskLevel.CHANGE);
        assertThat(CommandPolicy.classify("uuid_kill abc").permissions()).containsExactly("call:hangup");
        assertThat(CommandPolicy.classify("uuid_transfer abc 1000").permissions()).containsExactly("call:transfer");
        assertThat(CommandPolicy.classify("uuid_setvar a b c").permissions()).containsExactly("call:setvar");
        assertThat(CommandPolicy.classify("load mod_xml_curl").permissions()).containsExactly("module:load");
        assertThat(CommandPolicy.classify("reloadxml").level()).isEqualTo(RiskLevel.CHANGE);
        assertThat(CommandPolicy.classify("sofia profile internal rescan").level()).isEqualTo(RiskLevel.CHANGE);
    }

    @Test
    void highRiskCommands() {
        assertThat(CommandPolicy.classify("unload mod_sofia").level()).isEqualTo(RiskLevel.HIGH);
        assertThat(CommandPolicy.classify("unload mod_sofia").permissions()).containsExactly("module:unload");
        assertThat(CommandPolicy.classify("sofia profile internal stop").level()).isEqualTo(RiskLevel.HIGH);
        assertThat(CommandPolicy.classify("sofia profile internal restart").level()).isEqualTo(RiskLevel.HIGH);
        assertThat(CommandPolicy.classify("fsctl shutdown").level()).isEqualTo(RiskLevel.HIGH);
        assertThat(CommandPolicy.classify("fsctl max_sessions 10").level()).isEqualTo(RiskLevel.HIGH);
        assertThat(CommandPolicy.classify("hupall").level()).isEqualTo(RiskLevel.HIGH);
        assertThat(CommandPolicy.classify("some_unknown_api x").level()).isEqualTo(RiskLevel.HIGH);
    }

    @Test
    void heavyQueries() {
        assertThat(CommandPolicy.classify("show channels").heavy()).isTrue();
        assertThat(CommandPolicy.classify("show channels as json").heavy()).isTrue();
        assertThat(CommandPolicy.classify("show channels count").heavy()).isFalse();
        assertThat(CommandPolicy.classify("sofia status profile internal reg").heavy()).isTrue();
        assertThat(CommandPolicy.classify("status").heavy()).isFalse();
    }
}
