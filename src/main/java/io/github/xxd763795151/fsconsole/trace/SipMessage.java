package io.github.xxd763795151.fsconsole.trace;

import io.github.xxd763795151.fsconsole.common.MaskUtils;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 平台捕获到的一条 SIP 消息（只在内存中保留，认证信息与 SRTP 密钥已脱敏，长度受限）。
 *
 * @param send          true 为 FreeSWITCH 发出，false 为收到
 * @param logTime       FreeSWITCH 输出的时间（时:分:秒.微秒，节点本地时间）
 * @param method        请求方法；响应为 CSeq 中的方法
 * @param statusCode    响应码，请求为 null
 * @param profile       推断的所属 Profile（siptrace 输出不含 Profile），无法推断为 null
 * @param profileSource 推断依据：ENDPOINT（本端地址匹配）/ CALL_ID（同一 Call-ID 已推断）/ ONLY_TRACED（节点上只追踪一个 Profile）
 * @param incomplete    消息不完整（输出交错、日志被丢弃或连接中断）
 * @param truncated     超过保留长度被截断
 */
public record SipMessage(long seq, Instant receivedAt, boolean send, String transport, String remoteAddress,
                         int remotePort, int bytes, String logTime, boolean request, String method, Integer statusCode,
                         String reason, String requestUri, String callId, String cseq, String from, String to,
                         String via, String contact, String userAgent, String profile, String profileSource,
                         String text, boolean incomplete, boolean truncated) {

    /** 紧凑头名 → 完整头名。 */
    private static final Map<String, String> COMPACT = Map.ofEntries(
            Map.entry("i", "call-id"), Map.entry("v", "via"), Map.entry("f", "from"), Map.entry("t", "to"),
            Map.entry("m", "contact"), Map.entry("l", "content-length"), Map.entry("c", "content-type"),
            Map.entry("k", "supported"), Map.entry("s", "subject"), Map.entry("e", "content-encoding"),
            Map.entry("o", "event"), Map.entry("u", "allow-events"), Map.entry("r", "refer-to"),
            Map.entry("b", "referred-by"), Map.entry("x", "session-expires"));
    private static final Pattern REQUEST_LINE = Pattern.compile("^([A-Za-z]+) (\\S+) SIP/2\\.0$");
    private static final Pattern STATUS_LINE = Pattern.compile("^SIP/2\\.0 (\\d{3})\\s*(.*)$");
    /** SDP 中的 SRTP 密钥。 */
    private static final Pattern SDP_CRYPTO = Pattern.compile("(?i)(a=crypto:\\S+\\s+\\S+\\s+inline:)[^\\s|]+");
    /** URI / Via 中的 host[:port]（IPv6 在方括号内）。 */
    private static final Pattern HOST_PORT = Pattern.compile("(?i)(?:sips?:(?:[^@;>\\s]+@)?|SIP/2\\.0/[A-Za-z]+\\s+)(\\[[0-9A-Fa-f:.]+]|[A-Za-z0-9.\\-]+)(?::(\\d+))?");

    /**
     * 由跟踪块构造消息。
     *
     * @param maskPhone 是否对号码脱敏（与实时日志的号码脱敏设置一致）
     */
    static Parsed parse(SipTraceParser.Block block, boolean maskPhone) {
        List<String> lines = new ArrayList<>(block.lines().size());
        for (String l : block.lines()) {
            lines.add(SDP_CRYPTO.matcher(MaskUtils.mask(l, maskPhone)).replaceAll("$1" + MaskUtils.MASK));
        }
        String first = lines.isEmpty() ? "" : lines.getFirst().trim();
        boolean request = false;
        String method = null;
        Integer status = null;
        String reason = null;
        String requestUri = null;
        Matcher rm = REQUEST_LINE.matcher(first);
        Matcher sm = STATUS_LINE.matcher(first);
        if (rm.matches()) {
            request = true;
            method = rm.group(1).toUpperCase(Locale.ROOT);
            requestUri = rm.group(2);
        } else if (sm.matches()) {
            status = Integer.parseInt(sm.group(1));
            reason = sm.group(2).trim();
        }
        String callId = null;
        String cseq = null;
        String from = null;
        String to = null;
        String via = null;
        String contact = null;
        String userAgent = null;
        Set<String> endpoints = new LinkedHashSet<>();
        if (requestUri != null) {
            collectEndpoints(requestUri, endpoints, block.transport());
        }
        boolean firstViaSeen = false;
        for (int i = 1; i < lines.size(); i++) {
            String line = lines.get(i);
            if (line.isBlank()) {
                break;
            }
            int colon = line.indexOf(':');
            if (colon <= 0) {
                continue;
            }
            String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            name = COMPACT.getOrDefault(name, name);
            String value = line.substring(colon + 1).trim();
            switch (name) {
                case "call-id" -> callId = callId == null ? value : callId;
                case "cseq" -> cseq = cseq == null ? value : cseq;
                case "from" -> from = from == null ? value : from;
                case "to" -> to = to == null ? value : to;
                case "contact" -> {
                    contact = contact == null ? value : contact;
                    collectEndpoints(value, endpoints, block.transport());
                }
                case "via" -> {
                    // 只有最上面的 Via 指向本跳：发出的请求 / 收到的响应中它是本端地址
                    if (!firstViaSeen) {
                        via = value;
                        firstViaSeen = true;
                        collectEndpoints(value, endpoints, block.transport());
                    }
                }
                case "user-agent", "server" -> userAgent = userAgent == null ? value : userAgent;
                default -> {
                }
            }
        }
        if (method == null && cseq != null) {
            String[] c = cseq.trim().split("\\s+");
            method = c.length >= 2 ? c[1].toUpperCase(Locale.ROOT) : null;
        }
        return new Parsed(block, request, method, status, reason, requestUri, callId, cseq, from, to, via, contact,
                userAgent, String.join("\n", lines), endpoints);
    }

    /**
     * 解析结果（尚未分配序号与 Profile）。
     *
     * @param endpoints 消息中出现的本端候选地址（host:port，端口缺省按传输补全），用于推断 Profile
     */
    record Parsed(SipTraceParser.Block block, boolean request, String method, Integer statusCode, String reason,
                  String requestUri, String callId, String cseq, String from, String to, String via, String contact,
                  String userAgent, String text, Set<String> endpoints) {

        SipMessage toMessage(long seq, String profile, String profileSource) {
            return new SipMessage(seq, block.receivedAt(), block.send(), block.transport(), block.remoteAddress(),
                    block.remotePort(), block.bytes(), block.logTime(), request, method, statusCode, reason, requestUri,
                    callId, cseq, from, to, via, contact, userAgent, profile, profileSource, text, block.incomplete(),
                    block.truncated());
        }
    }

    static void collectEndpoints(String value, Set<String> out, String transport) {
        Matcher m = HOST_PORT.matcher(value);
        while (m.find()) {
            String host = m.group(1).toLowerCase(Locale.ROOT);
            if (host.startsWith("[") && host.endsWith("]")) {
                host = host.substring(1, host.length() - 1);
            }
            String port = m.group(2) != null ? m.group(2) : defaultPort(value, transport);
            out.add(host + ":" + port);
        }
    }

    private static String defaultPort(String value, String transport) {
        String v = value.toLowerCase(Locale.ROOT);
        boolean tls = v.startsWith("sips:") || v.contains("sip/2.0/tls") || "tls".equals(transport) || "wss".equals(transport);
        return tls ? "5061" : "5060";
    }

    /** 状态行或请求行摘要，例如 "INVITE sip:1000@..." / "200 OK (INVITE)"。 */
    public String summary() {
        if (request) {
            return method + " " + requestUri;
        }
        if (statusCode != null) {
            return statusCode + " " + (reason == null ? "" : reason) + (method == null ? "" : " (" + method + ")");
        }
        return "(无法解析的消息)";
    }
}
