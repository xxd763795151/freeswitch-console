package io.github.xxd763795151.fsconsole.esl.parser;

import io.github.xxd763795151.fsconsole.common.MaskUtils;
import org.w3c.dom.Element;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 解析 sofia xmlstatus 系列命令输出。
 */
public final class SofiaParser {

    /** sip:mod_sofia@1.2.3.4:5060 或 IPv6 形式 sip:mod_sofia@[::1]:5080。 */
    private static final Pattern SIP_URL = Pattern.compile("sips?:[^@]*@(\\[[^\\]]+]|[^:;>]+)(?::(\\d+))?");
    private static final Pattern RUNNING = Pattern.compile("^(\\w+)(?:\\s*\\((\\d+)\\))?");
    private static final Pattern EXP = Pattern.compile("EXP\\(([^)]+)\\)");
    private static final Pattern EXPSECS = Pattern.compile("EXPSECS\\((\\d+)\\)");

    private SofiaParser() {
    }

    /** sofia xmlstatus 中的条目（profile / gateway / alias）。 */
    public record SofiaEntry(String name, String type, String data, String state) {
    }

    public record ProfileSummary(String name, String url, String sipIp, Integer sipPort, String state,
                                 Integer inUse, List<String> aliases, int gatewayCount) {
    }

    public record Registration(String profile, String callId, String user, String contact, String agent,
                               String status, String expires, Long expiresInSeconds, String pingStatus,
                               String networkIp, String networkPort, String sipAuthUser, String sipAuthRealm,
                               String host) {
    }

    public static List<SofiaEntry> entries(String xml) {
        Element root = XmlParser.parse(xml);
        List<SofiaEntry> list = new ArrayList<>();
        for (Element e : XmlParser.children(root, null)) {
            Map<String, String> m = XmlParser.leafMap(e);
            list.add(new SofiaEntry(m.getOrDefault("name", ""), m.getOrDefault("type", e.getTagName()),
                    m.getOrDefault("data", ""), m.getOrDefault("state", "")));
        }
        return list;
    }

    public static List<ProfileSummary> profiles(String xml) {
        List<SofiaEntry> entries = entries(xml);
        List<ProfileSummary> result = new ArrayList<>();
        Map<String, Integer> gatewayCount = new LinkedHashMap<>();
        Map<String, List<String>> aliases = new LinkedHashMap<>();
        for (SofiaEntry e : entries) {
            if ("gateway".equals(e.type())) {
                int idx = e.name().indexOf("::");
                if (idx > 0) {
                    gatewayCount.merge(e.name().substring(0, idx), 1, Integer::sum);
                }
            } else if ("alias".equals(e.type())) {
                aliases.computeIfAbsent(e.data(), k -> new ArrayList<>()).add(e.name());
            }
        }
        // 同一 profile 可能因 TLS 出现多条，按名称去重保留第一条
        Map<String, Boolean> seen = new LinkedHashMap<>();
        for (SofiaEntry e : entries) {
            if (!"profile".equals(e.type()) || seen.putIfAbsent(e.name(), true) != null) {
                continue;
            }
            String ip = null;
            Integer port = null;
            Matcher m = SIP_URL.matcher(e.data());
            if (m.find()) {
                ip = m.group(1);
                port = m.group(2) == null ? null : Integer.parseInt(m.group(2));
            }
            Integer inUse = null;
            String state = e.state();
            Matcher r = RUNNING.matcher(state);
            if (r.find() && r.group(2) != null) {
                inUse = Integer.parseInt(r.group(2));
            }
            result.add(new ProfileSummary(e.name(), e.data(), ip, port, state, inUse,
                    aliases.getOrDefault(e.name(), List.of()), gatewayCount.getOrDefault(e.name(), 0)));
        }
        return result;
    }

    /**
     * 按 sofia xmlstatus gateway 中每个网关的 profile 字段统计各 Profile 的网关数。
     * sofia xmlstatus 的网关条目在部分版本中不带 "profile::" 前缀，无法据此统计。
     */
    public static List<ProfileSummary> withGatewayCounts(List<ProfileSummary> profiles,
                                                         List<Map<String, String>> gateways) {
        if (profiles == null || gateways == null) {
            return profiles;
        }
        Map<String, Integer> counts = new LinkedHashMap<>();
        for (Map<String, String> g : gateways) {
            String profile = g.get("profile");
            if (profile != null) {
                counts.merge(profile, 1, Integer::sum);
            }
        }
        List<ProfileSummary> result = new ArrayList<>(profiles.size());
        for (ProfileSummary p : profiles) {
            result.add(new ProfileSummary(p.name(), p.url(), p.sipIp(), p.sipPort(), p.state(), p.inUse(), p.aliases(),
                    counts.getOrDefault(p.name(), 0)));
        }
        return result;
    }

    /** sofia xmlstatus profile NAME：返回 profile-info 字段。 */
    public static Map<String, String> profileInfo(String xml) {
        Element root = XmlParser.parse(xml);
        Element info = XmlParser.child(root, "profile-info");
        return info == null ? XmlParser.leafMap(root) : XmlParser.leafMap(info);
    }

    /** sofia xmlstatus gateway：返回每个网关的字段（敏感字段脱敏）。 */
    public static List<Map<String, String>> gateways(String xml) {
        Element root = XmlParser.parse(xml);
        List<Element> items = "gateway".equals(root.getTagName()) ? List.of(root) : XmlParser.children(root, "gateway");
        List<Map<String, String>> result = new ArrayList<>();
        for (Element g : items) {
            result.add(maskGateway(XmlParser.leafMap(g)));
        }
        return result;
    }

    private static Map<String, String> maskGateway(Map<String, String> raw) {
        Map<String, String> m = new LinkedHashMap<>();
        raw.forEach((k, v) -> m.put(k, MaskUtils.isSensitiveKey(k) && !"no".equalsIgnoreCase(v) && !v.isEmpty()
                ? MaskUtils.MASK : v));
        return m;
    }

    /** sofia xmlstatus profile NAME reg [filter]。 */
    public static List<Registration> registrations(String profile, String xml) {
        Element root = XmlParser.parse(xml);
        Element regs = XmlParser.child(root, "registrations");
        List<Registration> result = new ArrayList<>();
        if (regs == null) {
            return result;
        }
        for (Element r : XmlParser.children(regs, "registration")) {
            Map<String, String> m = XmlParser.leafMap(r);
            String status = m.getOrDefault("status", "");
            String exp = null;
            Long expSecs = null;
            Matcher em = EXP.matcher(status);
            if (em.find()) {
                exp = em.group(1);
            }
            Matcher sm = EXPSECS.matcher(status);
            if (sm.find()) {
                expSecs = Long.parseLong(sm.group(1));
            }
            result.add(new Registration(profile, m.get("call-id"), m.get("user"), m.get("contact"), m.get("agent"),
                    status, exp, expSecs, m.get("ping-status"), m.get("network-ip"), m.get("network-port"),
                    m.get("sip-auth-user"), m.get("sip-auth-realm"), m.get("host")));
        }
        return result;
    }
}
