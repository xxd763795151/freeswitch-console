package io.github.xxd763795151.fsconsole.siptest;

import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.Validators;
import org.springframework.util.StringUtils;

import java.util.Locale;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 由注册记录中的 Contact 解析出的单个拨号目标。只拨这一个 Contact URI，
 * 不经过分机/注册查找（那会呼叫该分机的全部 Contact）。
 * <p>
 * Contact 经过严格解析与校验：只保留 transport 参数，丢弃 fs_nat / fs_path 等参数后，
 * 按注册来源地址（network-ip/port）重新生成 fs_path，避免直接拼接未经处理的 Contact 字符串。
 */
public record ContactTarget(String profile, String scheme, String user, String host, Integer port,
                            String transport, String fsPath) {

    private static final Pattern URI = Pattern.compile(
            "^(sips?):([^@;]+)@(\\[[0-9A-Fa-f:.]{2,45}]|[A-Za-z0-9.\\-]{1,253})(?::(\\d{1,5}))?((?:;[^;]*)*)$");
    private static final Pattern USER = Pattern.compile("^[A-Za-z0-9_.+\\-%]{1,64}$");
    private static final Pattern PARAM = Pattern.compile("^[A-Za-z0-9_.\\-]+(?:=[A-Za-z0-9_.\\-%:]*)?$");
    private static final Pattern FS_PATH = Pattern.compile("(?i);fs_path=(?:<[^>]*>|[^;]*)");
    private static final Pattern STATUS_TRANSPORT = Pattern.compile("(?i)Registered\\(([A-Za-z]+)(-NAT)?\\)");
    private static final Pattern IPV4_OR_HOST = Pattern.compile("^[A-Za-z0-9.\\-]{1,253}$");
    private static final Pattern IPV6 = Pattern.compile("^\\[?[0-9A-Fa-f:.]{2,45}]?$");
    private static final Pattern PORT = Pattern.compile("^\\d{1,5}$");
    private static final Set<String> TRANSPORTS = Set.of("udp", "tcp", "tls", "ws", "wss");

    /**
     * @param contact     注册记录中的 Contact，例如 {@code "1000" <sip:1000@192.168.1.20:5060;transport=udp>}
     * @param status      注册状态，例如 {@code Registered(UDP-NAT)(unknown) EXP(...)}，用于推断传输方式与 NAT
     * @param networkIp   注册请求的来源地址
     * @param networkPort 注册请求的来源端口
     */
    public static ContactTarget parse(String profile, String contact, String status, String networkIp,
                                      String networkPort) {
        Validators.identifier(profile, "Profile");
        if (!StringUtils.hasText(contact)) {
            throw unreliable("注册记录缺少 Contact");
        }
        String uri = FS_PATH.matcher(extractUri(contact.trim())).replaceAll("");
        Matcher m = URI.matcher(uri);
        if (!m.matches()) {
            throw unreliable("Contact URI 格式无法识别");
        }
        String scheme = m.group(1).toLowerCase(Locale.ROOT);
        String user = m.group(2);
        if (!USER.matcher(user).matches()) {
            throw unreliable("Contact 用户部分包含不支持的字符");
        }
        String host = m.group(3);
        Integer port = m.group(4) == null ? null : parsePort(m.group(4));
        String transport = null;
        boolean nat = false;
        String params = m.group(5);
        if (!params.isEmpty()) {
            for (String p : params.substring(1).split(";")) {
                if (p.isEmpty()) {
                    continue;
                }
                if (!PARAM.matcher(p).matches()) {
                    throw unreliable("Contact 参数包含不支持的字符");
                }
                int eq = p.indexOf('=');
                String key = (eq < 0 ? p : p.substring(0, eq)).toLowerCase(Locale.ROOT);
                String value = eq < 0 ? "" : p.substring(eq + 1).toLowerCase(Locale.ROOT);
                if ("transport".equals(key)) {
                    if (!TRANSPORTS.contains(value)) {
                        throw unreliable("不支持的传输方式 " + value);
                    }
                    transport = value;
                } else if ("fs_nat".equals(key)) {
                    nat = "yes".equals(value);
                }
            }
        }
        if (status != null) {
            Matcher sm = STATUS_TRANSPORT.matcher(status);
            if (sm.find()) {
                String t = sm.group(1).toLowerCase(Locale.ROOT);
                if (transport == null && TRANSPORTS.contains(t)) {
                    transport = t;
                }
                nat |= sm.group(2) != null;
            }
        }
        String fsPath = null;
        String netHost = normalizeHost(networkIp);
        Integer netPort = StringUtils.hasText(networkPort) && PORT.matcher(networkPort.trim()).matches()
                ? parsePort(networkPort.trim()) : null;
        if (netHost != null && netPort != null) {
            int contactPort = port != null ? port : ("sips".equals(scheme) || "tls".equals(transport) ? 5061 : 5060);
            if (nat || !netHost.equalsIgnoreCase(host) || netPort != contactPort) {
                fsPath = "sip:" + netHost + ":" + netPort + (transport == null ? "" : ";transport=" + transport);
            }
        } else if (nat) {
            throw unreliable("终端位于 NAT 后但注册记录缺少来源地址");
        }
        return new ContactTarget(profile, scheme, user, host, port, transport, fsPath);
    }

    /** sofia 拨号串：sofia/PROFILE/sip:user@host:port;transport=x;fs_path=&lt;sip:ip:port&gt;。 */
    public String dialString() {
        StringBuilder sb = new StringBuilder("sofia/").append(profile).append('/').append(scheme).append(':')
                .append(user).append('@').append(host);
        if (port != null) {
            sb.append(':').append(port);
        }
        if (transport != null) {
            sb.append(";transport=").append(transport);
        }
        if (fsPath != null) {
            sb.append(";fs_path=<").append(fsPath).append('>');
        }
        return sb.toString();
    }

    /** 便于展示与比较的终端地址。 */
    public String address() {
        return user + "@" + host + (port == null ? "" : ":" + port) + (transport == null ? "" : ";" + transport);
    }

    /** 取出尖括号内的 URI（考虑 fs_path=&lt;...&gt; 嵌套）；没有尖括号时取整个值。 */
    private static String extractUri(String contact) {
        int start = contact.indexOf('<');
        if (start < 0) {
            return contact;
        }
        int depth = 0;
        for (int i = start; i < contact.length(); i++) {
            char c = contact.charAt(i);
            if (c == '<') {
                depth++;
            } else if (c == '>' && --depth == 0) {
                return contact.substring(start + 1, i).trim();
            }
        }
        throw unreliable("Contact 尖括号不匹配");
    }

    private static String normalizeHost(String ip) {
        if (!StringUtils.hasText(ip)) {
            return null;
        }
        String v = ip.trim();
        if (v.indexOf(':') >= 0) {
            if (!IPV6.matcher(v).matches()) {
                return null;
            }
            return v.startsWith("[") ? v : "[" + v + "]";
        }
        return IPV4_OR_HOST.matcher(v).matches() ? v : null;
    }

    private static int parsePort(String v) {
        int p = Integer.parseInt(v);
        if (p < 1 || p > 65535) {
            throw unreliable("端口超出范围");
        }
        return p;
    }

    private static BizException unreliable(String why) {
        return BizException.badRequest("无法可靠定位该 Contact（" + why + "），已拒绝测试，不会改为呼叫整个分机");
    }
}
