package io.github.xxd763795151.fsconsole.esl.parser;

import io.github.xxd763795151.esl.event.EslEvent;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 解析 status 输出与 HEARTBEAT 事件。
 */
public final class StatusParser {

    private static final Pattern UPTIME = Pattern.compile(
            "(\\d+) years?, (\\d+) days?, (\\d+) hours?, (\\d+) minutes?, (\\d+) seconds?");
    private static final Pattern VERSION = Pattern.compile("FreeSWITCH \\(Version ([^)]+)\\) is (\\w+)");
    private static final Pattern SINCE = Pattern.compile("(\\d+) session\\(s\\) since startup");
    private static final Pattern SESSIONS = Pattern.compile("(\\d+) session\\(s\\) - peak (\\d+), last 5min (\\d+)");
    private static final Pattern SPS = Pattern.compile(
            "(\\d+) session\\(s\\) per Sec out of max (\\d+), peak (\\d+), last 5min (\\d+)");
    private static final Pattern MAX = Pattern.compile("(\\d+) session\\(s\\) max");
    private static final Pattern IDLE = Pattern.compile("min idle cpu ([\\d.]+)/([\\d.]+)");
    private static final Pattern COUNT = Pattern.compile("(\\d+) total\\.");

    private StatusParser() {
    }

    public static StatusInfo parse(String text) {
        if (text == null) {
            return null;
        }
        Long uptime = null;
        Matcher m = UPTIME.matcher(text);
        if (m.find()) {
            uptime = uptimeSeconds(m);
        }
        String version = null;
        Boolean ready = null;
        m = VERSION.matcher(text);
        if (m.find()) {
            version = m.group(1).trim();
            ready = "ready".equalsIgnoreCase(m.group(2));
        }
        Long since = null;
        m = SINCE.matcher(text);
        if (m.find()) {
            since = Long.parseLong(m.group(1));
        }
        Integer sessions = null;
        Integer peak = null;
        Integer peak5 = null;
        m = SESSIONS.matcher(text);
        if (m.find()) {
            sessions = Integer.parseInt(m.group(1));
            peak = Integer.parseInt(m.group(2));
            peak5 = Integer.parseInt(m.group(3));
        }
        Integer sps = null;
        Integer spsMax = null;
        Integer spsPeak = null;
        Integer spsPeak5 = null;
        m = SPS.matcher(text);
        if (m.find()) {
            sps = Integer.parseInt(m.group(1));
            spsMax = Integer.parseInt(m.group(2));
            spsPeak = Integer.parseInt(m.group(3));
            spsPeak5 = Integer.parseInt(m.group(4));
        }
        Integer max = null;
        m = MAX.matcher(text);
        if (m.find()) {
            max = Integer.parseInt(m.group(1));
        }
        Double idle = null;
        m = IDLE.matcher(text);
        if (m.find()) {
            idle = Double.parseDouble(m.group(2));
        }
        return new StatusInfo(uptime, version, ready, since, sessions, peak, peak5, sps, spsMax, spsPeak,
                spsPeak5, max, idle);
    }

    private static long uptimeSeconds(Matcher m) {
        long years = Long.parseLong(m.group(1));
        long days = Long.parseLong(m.group(2));
        long hours = Long.parseLong(m.group(3));
        long minutes = Long.parseLong(m.group(4));
        long seconds = Long.parseLong(m.group(5));
        return (((years * 365 + days) * 24 + hours) * 60 + minutes) * 60 + seconds;
    }

    /** HEARTBEAT 事件。 */
    public static StatusInfo fromHeartbeat(EslEvent e) {
        Long uptime = null;
        String msec = e.header("Uptime-msec");
        if (msec != null && !msec.isBlank()) {
            uptime = Long.parseLong(msec.trim()) / 1000;
        }
        String version = e.header("FreeSWITCH-Version");
        Double idle = null;
        String idleText = e.header("Idle-CPU");
        if (idleText != null && !idleText.isBlank()) {
            try {
                idle = Double.parseDouble(idleText.trim());
            } catch (NumberFormatException ignored) {
                // 忽略
            }
        }
        // HEARTBEAT 中 Session-Per-Sec-Last 为上一秒速率，Session-Per-Sec-Max 为峰值；不含配置的 SPS 上限
        Integer sps = intHeader(e, "Session-Per-Sec-Last");
        if (sps == null) {
            sps = intHeader(e, "Session-Per-Sec");
        }
        return new StatusInfo(uptime, version, true, longHeader(e, "Session-Since-Startup"),
                intHeader(e, "Session-Count"), intHeader(e, "Session-Peak-Max"), intHeader(e, "Session-Peak-FiveMin"),
                sps, null, intHeader(e, "Session-Per-Sec-Max"), intHeader(e, "Session-Per-Sec-FiveMin"),
                intHeader(e, "Max-Sessions"), idle);
    }

    private static Integer intHeader(EslEvent e, String name) {
        Long v = longHeader(e, name);
        return v == null ? null : v.intValue();
    }

    private static Long longHeader(EslEvent e, String name) {
        String v = e.header(name);
        if (v == null || v.isBlank()) {
            return null;
        }
        try {
            return Long.parseLong(v.trim());
        } catch (NumberFormatException ex) {
            return null;
        }
    }

    /** "show channels count" / "show calls count" 输出中的 "N total."。 */
    public static Integer parseCount(String text) {
        if (text == null) {
            return null;
        }
        Matcher m = COUNT.matcher(text);
        return m.find() ? Integer.parseInt(m.group(1)) : null;
    }
}
