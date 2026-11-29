package io.github.xxd763795151.fsconsole.console;

import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.Validators;
import io.github.xxd763795151.fsconsole.console.CommandCatalog.Param;
import io.github.xxd763795151.fsconsole.console.CommandCatalog.ParamType;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 命令模板渲染与定义校验（内置命令库与可管理模板共用）。参数以 ${name} 表示，按类型校验后替换；
 * 渲染结果仍需经过与原始命令相同的风险分级与授权，模板本身不决定风险。
 */
public final class TemplateRenderer {

    static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{(\\w+)}");
    private static final Pattern PARAM_NAME = Pattern.compile("^[A-Za-z][A-Za-z0-9_]{0,31}$");
    private static final Pattern COMMAND_NAME = Pattern.compile("^[A-Za-z][A-Za-z0-9_]{0,63}$");
    private static final int MAX_PARAMS = 10;

    private TemplateRenderer() {
    }

    /** 按参数类型校验后渲染；非必填参数为空时去掉占位符。 */
    public static String render(String template, List<Param> params, Map<String, String> values) {
        Matcher m = PLACEHOLDER.matcher(template);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String name = m.group(1);
            Param param = params.stream().filter(p -> p.name().equals(name)).findFirst()
                    .orElseThrow(() -> new IllegalStateException("模板参数未定义: " + name));
            String value = values == null ? null : values.get(name);
            if (value == null || value.isBlank()) {
                if (param.required()) {
                    throw BizException.badRequest(param.label() + " 不能为空");
                }
                m.appendReplacement(sb, "");
                continue;
            }
            value = value.trim();
            if (param.type().pattern != null) {
                Validators.require(param.type().pattern, value, param.label());
            } else {
                Validators.safeText(value, param.label(), 512);
            }
            m.appendReplacement(sb, Matcher.quoteReplacement(value));
        }
        m.appendTail(sb);
        return sb.toString().trim().replaceAll("\\s{2,}", " ");
    }

    /** 用各类型的样例值渲染，仅用于展示预估风险（实际风险以执行时的渲染结果为准）。 */
    public static String sample(String template, List<Param> params) {
        Matcher m = PLACEHOLDER.matcher(template);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String name = m.group(1);
            ParamType type = params.stream().filter(p -> p.name().equals(name)).map(Param::type).findFirst()
                    .orElse(ParamType.TEXT);
            String v = switch (type) {
                case UUID -> "00000000-0000-0000-0000-000000000001";
                case NUMBER -> "1";
                default -> "x";
            };
            m.appendReplacement(sb, v);
        }
        m.appendTail(sb);
        return sb.toString().trim();
    }

    /**
     * 校验模板定义：首个词必须是字面量命令名（不能由参数决定执行哪个命令）；占位符必须已定义；
     * 参数名合法且不重复；除占位符外不得含展开表达式或控制字符。
     */
    public static void validateDefinition(String template, List<Param> params) {
        if (template == null || template.isBlank()) {
            throw BizException.badRequest("命令模板不能为空");
        }
        String t = template.trim();
        Validators.safeText(PLACEHOLDER.matcher(t).replaceAll("x"), "命令模板", 1000);
        if (t.contains("$${") || PLACEHOLDER.matcher(t).replaceAll("").contains("${")) {
            throw BizException.badRequest("命令模板只能使用 ${参数名} 形式的占位符");
        }
        String first = t.split("\\s+")[0];
        if (!COMMAND_NAME.matcher(first).matches()) {
            throw BizException.badRequest("命令模板的第一个词必须是固定的命令名，不能使用参数");
        }
        List<Param> list = params == null ? List.of() : params;
        if (list.size() > MAX_PARAMS) {
            throw BizException.badRequest("参数不能超过 " + MAX_PARAMS + " 个");
        }
        Set<String> names = new HashSet<>();
        for (Param p : list) {
            if (p.name() == null || !PARAM_NAME.matcher(p.name()).matches()) {
                throw BizException.badRequest("参数名只能包含字母、数字和下划线，并以字母开头");
            }
            if (!names.add(p.name())) {
                throw BizException.badRequest("参数名重复: " + p.name());
            }
            if (p.type() == null) {
                throw BizException.badRequest("参数 " + p.name() + " 缺少类型");
            }
            Validators.safeText(p.label() == null || p.label().isBlank() ? p.name() : p.label(), "参数显示名", 32);
            if (p.description() != null && !p.description().isEmpty()) {
                Validators.safeText(p.description(), "参数说明", 200);
            }
        }
        Set<String> used = new HashSet<>();
        Matcher m = PLACEHOLDER.matcher(t);
        while (m.find()) {
            if (!names.contains(m.group(1))) {
                throw BizException.badRequest("占位符 ${" + m.group(1) + "} 没有对应的参数定义");
            }
            used.add(m.group(1));
        }
        for (String n : names) {
            if (!used.contains(n)) {
                throw BizException.badRequest("参数 " + n + " 未在命令模板中使用");
            }
        }
    }
}
