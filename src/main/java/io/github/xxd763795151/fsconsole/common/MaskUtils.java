package io.github.xxd763795151.fsconsole.common;

import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 敏感信息脱敏：认证字段、密码类变量、电话号码。
 */
public final class MaskUtils {

    public static final String MASK = "******";

    /** password=xxx / passwd: xxx 等认证字段。 */
    private static final Pattern AUTH_FIELD = Pattern.compile(
            "(?i)((?:password|passwd|pwd|secret|auth[_-]?password|ha1|ha1b)\\s*[=:]\\s*)(\"[^\"]*\"|[^\\s,;&\"]+)");
    private static final Pattern AUTH_HEADER = Pattern.compile("(?i)((?:Proxy-)?Authorization:\\s*\\w+\\s+).*");
    private static final Pattern DIGEST_RESPONSE = Pattern.compile("(?i)(response=\")[^\"]*(\")");
    /** 连续 7 位以上数字视为电话号码，保留前 3 位和后 2 位。 */
    private static final Pattern PHONE = Pattern.compile("(?<![\\d.:\\-])(\\+?\\d{3})(\\d{2,})(\\d{2})(?![\\d.:\\-])");

    private MaskUtils() {
    }

    public static String maskAuth(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String result = AUTH_HEADER.matcher(text).replaceAll("$1" + MASK);
        result = DIGEST_RESPONSE.matcher(result).replaceAll("$1" + MASK + "$2");
        return AUTH_FIELD.matcher(result).replaceAll("$1" + MASK);
    }

    public static String maskPhone(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        Matcher m = PHONE.matcher(text);
        StringBuilder sb = new StringBuilder();
        while (m.find()) {
            String middle = "*".repeat(Math.min(m.group(2).length(), 8));
            m.appendReplacement(sb, Matcher.quoteReplacement(m.group(1) + middle + m.group(3)));
        }
        m.appendTail(sb);
        return sb.toString();
    }

    /** 日志与命令结果：认证字段 + 可选号码脱敏。 */
    public static String mask(String text, boolean maskPhone) {
        String result = maskAuth(text);
        return maskPhone ? maskPhone(result) : result;
    }

    public static boolean isSensitiveKey(String key) {
        String k = key.toLowerCase(Locale.ROOT);
        return k.contains("password") || k.contains("passwd") || k.contains("secret")
                || k.contains("auth_pass") || k.endsWith("_ha1") || k.endsWith("_ha1b") || k.contains("token");
    }

    /** Channel 变量 / 网关字段中密码类的键值直接替换。 */
    public static Map<String, Object> maskSensitiveValues(Map<String, ?> source) {
        Map<String, Object> result = new LinkedHashMap<>();
        source.forEach((k, v) -> result.put(k, isSensitiveKey(k) && v != null && !"".equals(v) ? MASK : v));
        return result;
    }

    /** URL 中的认证信息（user:pass@）与敏感查询参数（token、sig、key 等）。 */
    private static final Pattern URL_USERINFO = Pattern.compile("(?i)^([a-z][a-z0-9+.\\-]*://)[^/@?#]*@");
    private static final Pattern URL_SENSITIVE_PARAM = Pattern.compile(
            "(?i)([?&](?:[a-z0-9_\\-]*(?:token|sig|signature|key|secret|password|passwd|pwd|auth|credential)[a-z0-9_\\-]*)=)[^&#]*");

    public static String maskUrl(String url) {
        if (url == null || url.isEmpty()) {
            return url;
        }
        String result = URL_USERINFO.matcher(url).replaceFirst("$1" + MASK + "@");
        return URL_SENSITIVE_PARAM.matcher(result).replaceAll("$1" + MASK);
    }

    public static String truncate(String text, int max) {
        if (text == null || text.length() <= max) {
            return text;
        }
        return text.substring(0, max) + "...";
    }
}
