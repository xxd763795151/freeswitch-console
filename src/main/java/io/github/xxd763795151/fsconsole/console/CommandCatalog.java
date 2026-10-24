package io.github.xxd763795151.fsconsole.console;

import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.Validators;
import io.github.xxd763795151.fsconsole.esl.CommandPolicy;
import io.github.xxd763795151.fsconsole.esl.RiskLevel;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 内置常用命令库。模板参数以 ${name} 表示，执行前按参数类型校验。
 */
public final class CommandCatalog {

    public enum ParamType {
        UUID(Validators.UUID),
        IDENTIFIER(Validators.IDENTIFIER),
        NUMBER(Validators.NUMBER),
        SIP_TOKEN(Validators.SIP_TOKEN),
        TEXT(null);

        final Pattern pattern;

        ParamType(Pattern pattern) {
            this.pattern = pattern;
        }
    }

    public record Param(String name, String label, ParamType type, boolean required, String description) {
    }

    public record Entry(String id, String category, String name, String template, String description,
                        List<Param> params, RiskLevel risk, String example, String condition, boolean bgapiSuggested) {
    }

    private static final Pattern PLACEHOLDER = Pattern.compile("\\$\\{(\\w+)}");

    private static final List<Entry> ENTRIES = List.of(
            entry("status", "基础", "运行状态", "status", "查看运行时长、会话数、SPS 与最大会话限制",
                    List.of(), "status", "所有版本", false),
            entry("version", "基础", "版本信息", "version", "查看 FreeSWITCH 版本", List.of(), "version", "所有版本", false),
            entry("uptime", "基础", "运行时长(秒)", "uptime s", "以秒为单位输出运行时长", List.of(), "uptime s", "1.6+", false),
            entry("hostname", "基础", "主机名", "hostname", "FreeSWITCH 所在主机名", List.of(), "hostname", "所有版本", false),
            entry("channels_count", "通话", "Channel 数量", "show channels count", "当前 Channel 总数（轻量）",
                    List.of(), "show channels count", "所有版本", false),
            entry("calls_count", "通话", "Call 数量", "show calls count", "当前 Call 总数（轻量）",
                    List.of(), "show calls count", "所有版本", false),
            entry("channels", "通话", "Channel 列表", "show channels", "完整 Channel 列表（较重，按需执行）",
                    List.of(), "show channels", "所有版本", false),
            entry("calls", "通话", "Call 列表", "show calls", "完整 Call 列表（较重，按需执行）",
                    List.of(), "show calls", "所有版本", false),
            entry("uuid_dump", "通话", "Channel 详情", "uuid_dump ${uuid}", "输出指定 Channel 的全部信息与变量",
                    List.of(new Param("uuid", "Channel UUID", ParamType.UUID, true, "目标 Channel")),
                    "uuid_dump 3f2a...", "Channel 存在", false),
            entry("uuid_getvar", "通话", "读取 Channel 变量", "uuid_getvar ${uuid} ${var}", "读取单个 Channel 变量",
                    List.of(new Param("uuid", "Channel UUID", ParamType.UUID, true, "目标 Channel"),
                            new Param("var", "变量名", ParamType.IDENTIFIER, true, "例如 sip_call_id")),
                    "uuid_getvar 3f2a... sip_call_id", "Channel 存在", false),
            entry("uuid_setvar", "通话", "设置 Channel 变量", "uuid_setvar ${uuid} ${var} ${value}",
                    "设置 Channel 变量（需 call:setvar 权限）",
                    List.of(new Param("uuid", "Channel UUID", ParamType.UUID, true, "目标 Channel"),
                            new Param("var", "变量名", ParamType.IDENTIFIER, true, "变量名"),
                            new Param("value", "变量值", ParamType.TEXT, true, "不允许变量展开表达式")),
                    "uuid_setvar 3f2a... hangup_after_bridge true", "Channel 存在", false),
            entry("uuid_kill", "通话", "挂断 Channel", "uuid_kill ${uuid}", "立即挂断指定 Channel（需 call:hangup 权限）",
                    List.of(new Param("uuid", "Channel UUID", ParamType.UUID, true, "目标 Channel")),
                    "uuid_kill 3f2a...", "Channel 存在", false),
            entry("modules", "模块", "已加载模块", "show modules", "列出已加载模块提供的接口", List.of(),
                    "show modules", "所有版本", false),
            entry("module_exists", "模块", "模块是否加载", "module_exists ${module}", "检查模块是否已加载",
                    List.of(new Param("module", "模块名", ParamType.IDENTIFIER, true, "例如 mod_sofia")),
                    "module_exists mod_sofia", "所有版本", false),
            entry("sofia_status", "SIP", "Sofia 状态", "sofia status", "Profile、网关与别名概览", List.of(),
                    "sofia status", "需加载 mod_sofia", false),
            entry("sofia_profile", "SIP", "Profile 详情", "sofia status profile ${profile}", "指定 Profile 的运行信息",
                    List.of(new Param("profile", "Profile", ParamType.IDENTIFIER, true, "例如 internal")),
                    "sofia status profile internal", "需加载 mod_sofia", false),
            entry("sofia_gateway", "SIP", "网关详情", "sofia status gateway ${gateway}", "指定网关的运行信息",
                    List.of(new Param("gateway", "网关名称", ParamType.IDENTIFIER, true, "网关名称")),
                    "sofia status gateway gw1", "需加载 mod_sofia", false),
            entry("sofia_reg", "SIP", "Profile 注册查询", "sofia status profile ${profile} reg ${user}",
                    "按用户查询 Profile 上的注册（较重，按需执行）",
                    List.of(new Param("profile", "Profile", ParamType.IDENTIFIER, true, "例如 internal"),
                            new Param("user", "用户", ParamType.SIP_TOKEN, true, "用户名或 user@domain")),
                    "sofia status profile internal reg 1000", "需加载 mod_sofia", false),
            entry("reloadxml", "配置", "重新加载 XML", "reloadxml", "重新加载 XML 配置（一般状态变更）", List.of(),
                    "reloadxml", "所有版本", true),
            entry("fsctl_last_sps", "运行参数", "最近 SPS", "fsctl last_sps", "最近一秒的会话创建速率", List.of(),
                    "fsctl last_sps", "所有版本", false),
            entry("fsctl_max_sessions", "运行参数", "最大会话限制", "fsctl max_sessions", "查询最大会话数限制", List.of(),
                    "fsctl max_sessions", "所有版本", false),
            entry("fsctl_sps", "运行参数", "SPS 限制", "fsctl sps", "查询 SPS 限制", List.of(), "fsctl sps", "所有版本", false),
            entry("fsctl_loglevel", "运行参数", "当前日志级别", "fsctl loglevel", "查询核心日志级别", List.of(),
                    "fsctl loglevel", "所有版本", false));

    private CommandCatalog() {
    }

    private static Entry entry(String id, String category, String name, String template, String description,
                               List<Param> params, String example, String condition, boolean bgapi) {
        RiskLevel risk = CommandPolicy.classify(example).level();
        return new Entry(id, category, name, template, description, params, risk, example, condition, bgapi);
    }

    public static List<Entry> all() {
        return ENTRIES;
    }

    public static Optional<Entry> find(String id) {
        return ENTRIES.stream().filter(e -> e.id().equals(id)).findFirst();
    }

    /** 按参数类型校验后渲染模板。 */
    public static String render(Entry entry, Map<String, String> values) {
        Matcher m = PLACEHOLDER.matcher(entry.template());
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String name = m.group(1);
            Param param = entry.params().stream().filter(p -> p.name().equals(name)).findFirst()
                    .orElseThrow(() -> new IllegalStateException("模板参数未定义: " + name));
            String value = values == null ? null : values.get(name);
            if (value == null || value.isBlank()) {
                throw BizException.badRequest(param.label() + " 不能为空");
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
        return sb.toString().trim();
    }
}
