package io.github.xxd763795151.fsconsole.siptest;

import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.MaskUtils;
import org.springframework.util.StringUtils;

import java.util.Locale;
import java.util.regex.Pattern;

/**
 * 测试音频地址。文件路径是 FreeSWITCH 节点主机上的路径；远程地址由节点自行下载。
 * 字符集严格受限：不允许空格、逗号、引号、括号、花括号、$、反斜杠等会改变 originate 参数结构的字符。
 */
public record AudioSource(String value, Kind kind) {

    public enum Kind { LOCAL, HTTP }

    private static final String EXT = "\\.(?i:wav|mp3|ogg|opus|flac|gsm|ul|ulaw|al|alaw|au|aif|aiff|r8|r16|raw|sln|sln16|g722|g729)";
    /** /path/to/file.wav 或 C:/path/file.wav（Windows 节点使用正斜杠）。 */
    private static final Pattern LOCAL = Pattern.compile("^(?:/|[A-Za-z]:/)[A-Za-z0-9_./\\-]{0,500}" + EXT + "$");
    private static final Pattern HTTP = Pattern.compile(
            "^https?://(?:[A-Za-z0-9_.~%\\-]+(?::[A-Za-z0-9_.~%\\-]*)?@)?(?:[A-Za-z0-9.\\-]{1,253}|\\[[0-9A-Fa-f:.]{2,45}])"
                    + "(?::\\d{1,5})?(?:/[A-Za-z0-9_.~%/\\-+=&?@:]*)?$");
    private static final int MAX_LENGTH = 1000;

    public static AudioSource parse(String raw) {
        if (!StringUtils.hasText(raw)) {
            throw BizException.badRequest("音频地址不能为空");
        }
        String v = raw.trim();
        if (v.length() > MAX_LENGTH) {
            throw BizException.badRequest("音频地址长度不能超过 " + MAX_LENGTH);
        }
        String lower = v.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://")) {
            if (!HTTP.matcher(v).matches()) {
                throw BizException.badRequest("音频 URL 格式不正确或包含不支持的字符（空格、逗号、引号、括号、$ 等）");
            }
            return new AudioSource(v, Kind.HTTP);
        }
        if (v.contains("://")) {
            throw BizException.badRequest("音频地址仅支持节点本地文件路径或 HTTP/HTTPS 地址");
        }
        if (!LOCAL.matcher(v).matches()) {
            throw BizException.badRequest("音频文件路径须为 FreeSWITCH 节点上的绝对路径（如 /usr/share/freeswitch/sounds/test.wav），"
                    + "只能包含字母、数字、_ . / -，且为支持的音频格式");
        }
        if (v.contains("/../") || v.contains("/./") || v.contains("//")) {
            throw BizException.badRequest("音频文件路径不能包含 .. 、. 或连续的 /");
        }
        return new AudioSource(v, Kind.LOCAL);
    }

    /** 审计、日志与页面展示使用的脱敏值。 */
    public String masked() {
        return kind == Kind.HTTP ? MaskUtils.maskUrl(value) : value;
    }
}
