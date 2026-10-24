package io.github.xxd763795151.fsconsole.common;

import java.util.regex.Pattern;

/**
 * 发往 FreeSWITCH 的参数格式校验。所有拼接进 ESL 命令的用户输入都必须先经过这里。
 */
public final class Validators {

    public static final Pattern UUID = Pattern.compile(
            "^[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}$");
    /** Profile、网关、模块名、上下文、变量名等标识符。 */
    public static final Pattern IDENTIFIER = Pattern.compile("^[A-Za-z0-9_][A-Za-z0-9_.\\-]{0,127}$");
    /** 转接目的地号码/分机。 */
    public static final Pattern DESTINATION = Pattern.compile("^[A-Za-z0-9_+*#.@:\\-]{1,128}$");
    public static final Pattern NUMBER = Pattern.compile("^-?\\d{1,18}$");
    public static final Pattern FILE_NAME = Pattern.compile("^[A-Za-z0-9_\\-.]{1,128}\\.(wav|mp3|ogg)$");
    /** SIP 用户/域查询字符串。 */
    public static final Pattern SIP_TOKEN = Pattern.compile("^[A-Za-z0-9_+.@\\-]{1,128}$");
    /** 测试主叫名称：不含空格、逗号、引号、括号等会破坏 originate 参数的字符。 */
    public static final Pattern CALLER_ID_NAME = Pattern.compile("^[\\p{L}\\p{N}_.\\-]{1,32}$");
    public static final Pattern CALLER_ID_NUMBER = Pattern.compile("^[0-9+*#]{1,32}$");

    private Validators() {
    }

    public static String require(Pattern pattern, String value, String field) {
        if (value == null || !pattern.matcher(value).matches()) {
            throw BizException.badRequest(field + " 格式不正确");
        }
        return value;
    }

    public static String uuid(String value) {
        return require(UUID, value, "UUID");
    }

    public static String identifier(String value, String field) {
        return require(IDENTIFIER, value, field);
    }

    /** 是否含有会破坏 ESL 协议帧的字符（换行、NUL）。 */
    public static boolean hasControlChars(String value) {
        return value.indexOf('\n') >= 0 || value.indexOf('\r') >= 0 || value.indexOf('\0') >= 0;
    }

    /** 是否含有变量展开 / API 展开表达式。 */
    public static boolean hasExpansion(String value) {
        return value.contains("${") || value.contains("$${");
    }

    /** 自由文本参数：禁止换行（防止 ESL 协议注入）以及变量/API 展开语法。 */
    public static String safeText(String value, String field, int maxLength) {
        if (value == null || value.isEmpty()) {
            throw BizException.badRequest(field + " 不能为空");
        }
        if (value.length() > maxLength) {
            throw BizException.badRequest(field + " 长度不能超过 " + maxLength);
        }
        if (hasControlChars(value)) {
            throw BizException.badRequest(field + " 不能包含换行或控制字符");
        }
        if (hasExpansion(value)) {
            throw BizException.badRequest(field + " 不能包含变量展开表达式");
        }
        return value;
    }
}
