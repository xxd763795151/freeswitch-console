package io.github.xxd763795151.fsconsole.console;

import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.console.CommandCatalog.Param;
import io.github.xxd763795151.fsconsole.console.CommandCatalog.ParamType;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class TemplateRendererTest {

    private static final List<Param> PARAMS = List.of(
            new Param("profile", "Profile", ParamType.IDENTIFIER, true, null),
            new Param("gw", "网关", ParamType.IDENTIFIER, false, null));

    @Test
    void rendersWithTypeValidationAndOptionalParams() {
        String t = "sofia profile ${profile} killgw ${gw}";
        assertThat(TemplateRenderer.render(t, PARAMS, Map.of("profile", "external", "gw", "gw1")))
                .isEqualTo("sofia profile external killgw gw1");
        assertThat(TemplateRenderer.render(t, PARAMS, Map.of("profile", "external"))).isEqualTo("sofia profile external killgw");
        assertThatThrownBy(() -> TemplateRenderer.render(t, PARAMS, Map.of("gw", "gw1")))
                .isInstanceOf(BizException.class).hasMessageContaining("Profile 不能为空");
        assertThatThrownBy(() -> TemplateRenderer.render(t, PARAMS, Map.of("profile", "a b")))
                .hasMessageContaining("格式不正确");
    }

    @Test
    void textParamsRejectExpansionAndNewlines() {
        List<Param> p = List.of(new Param("v", "值", ParamType.TEXT, true, null));
        assertThatThrownBy(() -> TemplateRenderer.render("uuid_setvar x y ${v}", p, Map.of("v", "${system ls}")))
                .hasMessageContaining("展开");
        assertThatThrownBy(() -> TemplateRenderer.render("uuid_setvar x y ${v}", p, Map.of("v", "a\nb")))
                .hasMessageContaining("控制字符");
    }

    @Test
    void definitionMustUseLiteralCommandAndDeclaredParams() {
        TemplateRenderer.validateDefinition("sofia profile ${profile} killgw ${gw}", PARAMS);
        assertThatThrownBy(() -> TemplateRenderer.validateDefinition("${profile} status", PARAMS))
                .hasMessageContaining("第一个词");
        assertThatThrownBy(() -> TemplateRenderer.validateDefinition("status ${other}", List.of()))
                .hasMessageContaining("没有对应的参数定义");
        assertThatThrownBy(() -> TemplateRenderer.validateDefinition("status", PARAMS))
                .hasMessageContaining("未在命令模板中使用");
        assertThatThrownBy(() -> TemplateRenderer.validateDefinition("status $${x}", List.of()))
                .hasMessageContaining("占位符");
        assertThatThrownBy(() -> TemplateRenderer.validateDefinition("status\nexit", List.of()))
                .hasMessageContaining("控制字符");
        assertThatThrownBy(() -> TemplateRenderer.validateDefinition("status ${a} ${a}",
                List.of(new Param("a", "a", ParamType.TEXT, true, null), new Param("a", "a", ParamType.TEXT, true, null))))
                .hasMessageContaining("重复");
    }

    @Test
    void sampleUsesTypeAppropriateValues() {
        assertThat(TemplateRenderer.sample("uuid_kill ${u}", List.of(new Param("u", "u", ParamType.UUID, true, null))))
                .isEqualTo("uuid_kill 00000000-0000-0000-0000-000000000001");
    }
}
