package io.github.xxd763795151.fsconsole.sim;

import io.github.xxd763795151.esl.test.FakeFreeSwitch;
import io.github.xxd763795151.esl.test.FakePeer;
import io.github.xxd763795151.esl.test.ReceivedCommand;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * 测试与本地演示用的模拟 FreeSWITCH：基于 esl-client 的 FakeFreeSwitch，
 * 对常用 API（status、show channels、sofia xmlstatus、uuid_dump 等）返回贴近真实格式的结果，
 * 并向订阅了 HEARTBEAT 的连接发送心跳、向开启 log 的连接推送日志。
 */
public final class SimulatedFreeSwitch implements AutoCloseable {

    private final FakeFreeSwitch fake;
    private final ScheduledExecutorService timer = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "sim-fs");
        t.setDaemon(true);
        return t;
    });
    private final Map<String, Map<String, String>> channels = new ConcurrentHashMap<>();
    private final List<FakePeer> heartbeatPeers = new CopyOnWriteArrayList<>();
    private final List<FakePeer> logPeers = new CopyOnWriteArrayList<>();
    private final List<String> received = new CopyOnWriteArrayList<>();
    private final AtomicInteger apiCount = new AtomicInteger();
    private final Instant startedAt = Instant.now().minusSeconds(3 * 86400 + 4 * 3600);
    private volatile long apiDelayMs;

    private SimulatedFreeSwitch(String password) {
        this.fake = FakeFreeSwitch.start().password(password).handler(this::handle);
        for (int i = 0; i < 3; i++) {
            addChannel("1000" + i, "1380013800" + i);
        }
        timer.scheduleAtFixedRate(this::heartbeat, 1, 20, TimeUnit.SECONDS);
        timer.scheduleAtFixedRate(this::emitLogs, 1, 1, TimeUnit.SECONDS);
    }

    public static SimulatedFreeSwitch start(String password) {
        return new SimulatedFreeSwitch(password);
    }

    public int port() {
        return fake.port();
    }

    /** 收到的命令行（api/bgapi 等）。 */
    public List<String> received() {
        return received;
    }

    public int apiCount() {
        return apiCount.get();
    }

    /** 模拟慢命令。 */
    public void apiDelay(long millis) {
        this.apiDelayMs = millis;
    }

    public void dropAllConnections() {
        fake.dropAllConnections();
    }

    public String addChannel(String cidNum, String dest) {
        String uuid = UUID.randomUUID().toString();
        Map<String, String> c = new LinkedHashMap<>();
        long now = Instant.now().getEpochSecond() - (long) (Math.random() * 300);
        c.put("uuid", uuid);
        c.put("direction", "inbound");
        c.put("created", java.time.LocalDateTime.now().withNano(0).toString().replace('T', ' '));
        c.put("created_epoch", String.valueOf(now));
        c.put("name", "sofia/internal/" + cidNum + "@192.168.1.10");
        c.put("state", "CS_EXECUTE");
        c.put("cid_name", cidNum);
        c.put("cid_num", cidNum);
        c.put("ip_addr", "192.168.1.10");
        c.put("dest", dest);
        c.put("application", "bridge");
        c.put("application_data", "sofia/gateway/gw1/" + dest);
        c.put("dialplan", "XML");
        c.put("context", "default");
        c.put("read_codec", "PCMA");
        c.put("read_rate", "8000");
        c.put("write_codec", "PCMA");
        c.put("write_rate", "8000");
        c.put("callstate", "ACTIVE");
        c.put("hostname", "sim-fs");
        c.put("call_uuid", uuid);
        channels.put(uuid, c);
        return uuid;
    }

    public java.util.Set<String> channelIds() {
        return channels.keySet();
    }

    private boolean handle(FakePeer peer, ReceivedCommand cmd) {
        String name = cmd.name();
        received.add(cmd.line());
        switch (name) {
            case "api" -> {
                apiCount.incrementAndGet();
                String output = api(cmd.argument());
                long delay = apiDelayMs;
                if (delay > 0) {
                    timer.schedule(() -> peer.apiResponse(output), delay, TimeUnit.MILLISECONDS);
                } else {
                    peer.apiResponse(output);
                }
                return true;
            }
            case "bgapi" -> {
                String jobUuid = cmd.header("Job-UUID");
                peer.reply("+OK Job-UUID: " + jobUuid, Map.of("Job-UUID", jobUuid));
                String output = api(cmd.argument());
                timer.schedule(() -> peer.event(Map.of("Event-Name", "BACKGROUND_JOB", "Job-UUID", jobUuid,
                        "Job-Command", cmd.argument()), output), 300, TimeUnit.MILLISECONDS);
                return true;
            }
            case "event" -> {
                if (cmd.argument().contains("HEARTBEAT")) {
                    heartbeatPeers.add(peer);
                    peer.closeFuture().thenRun(() -> heartbeatPeers.remove(peer));
                }
                return false;
            }
            case "log" -> {
                logPeers.add(peer);
                peer.closeFuture().thenRun(() -> logPeers.remove(peer));
                peer.reply("+OK log level " + cmd.argument() + " [" + 7 + "]");
                return true;
            }
            case "nolog" -> {
                logPeers.remove(peer);
                return false;
            }
            default -> {
                return false;
            }
        }
    }

    private String api(String line) {
        String[] t = line.trim().split("\\s+");
        String cmd = t[0];
        return switch (cmd) {
            case "status" -> status();
            case "version" -> "FreeSWITCH Version 1.10.12-release+git~20240301T000000Z~sim~64bit (git sim 2024-03-01 64bit)";
            case "uptime" -> String.valueOf(Instant.now().getEpochSecond() - startedAt.getEpochSecond());
            case "hostname" -> "sim-fs";
            case "show" -> show(line);
            case "sofia" -> sofia(t);
            case "uuid_exists" -> t.length > 1 && channels.containsKey(t[1]) ? "true" : "false";
            case "uuid_dump" -> dump(t);
            case "uuid_kill" -> {
                if (t.length > 1 && channels.remove(t[1]) != null) {
                    yield "+OK";
                }
                yield "-ERR No such channel!";
            }
            case "uuid_hold", "uuid_transfer", "uuid_record", "uuid_setvar" -> {
                String uuid = t.length > 1 && !"off".equals(t[1]) ? t[1] : t.length > 2 ? t[2] : "";
                yield channels.containsKey(uuid) ? "+OK" : "-ERR No such channel!";
            }
            case "reloadxml" -> "+OK [Success]";
            case "fsctl" -> t.length > 1 && "last_sps".equals(t[1]) ? "+OK last sps: 1" : "+OK";
            case "module_exists" -> t.length > 1 && t[1].equals("mod_sofia") ? "true" : "false";
            default -> "-ERR " + cmd + " Command not found!";
        };
    }

    private String status() {
        long up = Instant.now().getEpochSecond() - startedAt.getEpochSecond();
        long days = up / 86400;
        long hours = up % 86400 / 3600;
        long minutes = up % 3600 / 60;
        long seconds = up % 60;
        int n = channels.size();
        return "UP 0 years, " + days + " days, " + hours + " hours, " + minutes + " minutes, " + seconds
                + " seconds, 12 milliseconds, 34 microseconds\n"
                + "FreeSWITCH (Version 1.10.12 -release 64bit) is ready\n"
                + "1234 session(s) since startup\n"
                + n + " session(s) - peak 20, last 5min " + n + " \n"
                + "1 session(s) per Sec out of max 30, peak 5, last 5min 2 \n"
                + "1000 session(s) max\n"
                + "min idle cpu 0.00/97.50\n"
                + "Current Stack Size/Max 240K/8192K\n";
    }

    private String show(String line) {
        if (line.contains("count")) {
            int n = line.contains("calls") ? (channels.size() + 1) / 2 : channels.size();
            return "\n" + n + " total.\n";
        }
        if (line.contains("modules as json")) {
            return "{\"row_count\":4,\"rows\":["
                    + "{\"type\":\"api\",\"name\":\"status\",\"ikey\":\"mod_commands\",\"filename\":\"/usr/lib/freeswitch/mod/mod_commands.so\"},"
                    + "{\"type\":\"api\",\"name\":\"sofia\",\"ikey\":\"mod_sofia\",\"filename\":\"/usr/lib/freeswitch/mod/mod_sofia.so\"},"
                    + "{\"type\":\"endpoint\",\"name\":\"sofia\",\"ikey\":\"mod_sofia\",\"filename\":\"/usr/lib/freeswitch/mod/mod_sofia.so\"},"
                    + "{\"type\":\"application\",\"name\":\"bridge\",\"ikey\":\"mod_dptools\",\"filename\":\"/usr/lib/freeswitch/mod/mod_dptools.so\"}]}";
        }
        if (line.contains("channels as json") || line.contains("detailed_channels as json")) {
            if (channels.isEmpty()) {
                return "{\"row_count\":0}";
            }
            StringBuilder sb = new StringBuilder("{\"row_count\":").append(channels.size()).append(",\"rows\":[");
            List<String> rows = new ArrayList<>();
            for (Map<String, String> c : channels.values()) {
                Map<String, String> row = new LinkedHashMap<>(c);
                if (line.contains("detailed")) {
                    row.put("variable_sip_call_id", "callid-" + c.get("cid_num"));
                }
                rows.add(json(row));
            }
            return sb.append(String.join(",", rows)).append("]}").toString();
        }
        if (line.contains("channels") || line.contains("calls")) {
            StringBuilder sb = new StringBuilder("uuid,direction,created,name,state,cid_num,dest\n");
            channels.values().forEach(c -> sb.append(c.get("uuid")).append(',').append(c.get("direction")).append(',')
                    .append(c.get("created")).append(',').append(c.get("name")).append(',').append(c.get("state"))
                    .append(',').append(c.get("cid_num")).append(',').append(c.get("dest")).append('\n'));
            return sb.append('\n').append(channels.size()).append(" total.\n").toString();
        }
        return "+OK";
    }

    private String dump(String[] t) {
        Map<String, String> c = t.length > 1 ? channels.get(t[1]) : null;
        if (c == null) {
            return "-ERR No such channel!";
        }
        long createdUs = Long.parseLong(c.get("created_epoch")) * 1_000_000L;
        Map<String, String> d = new LinkedHashMap<>();
        d.put("Event-Name", "CHANNEL_DATA");
        d.put("Channel-State", c.get("state"));
        d.put("Channel-Call-State", c.get("callstate"));
        d.put("Unique-ID", c.get("uuid"));
        d.put("Call-Direction", c.get("direction"));
        d.put("Caller-Caller-ID-Name", c.get("cid_name"));
        d.put("Caller-Caller-ID-Number", c.get("cid_num"));
        d.put("Caller-Destination-Number", c.get("dest"));
        d.put("Caller-Channel-Created-Time", String.valueOf(createdUs));
        d.put("Caller-Channel-Answered-Time", String.valueOf(createdUs + 2_000_000L));
        d.put("Channel-Read-Codec-Name", c.get("read_codec"));
        d.put("Channel-Write-Codec-Name", c.get("write_codec"));
        d.put("variable_sip_call_id", "callid-" + c.get("cid_num"));
        d.put("variable_sip_from_user", c.get("cid_num"));
        d.put("variable_sip_auth_password", "secret123");
        d.put("variable_rtp_use_codec_name", c.get("read_codec"));
        d.put("variable_rtp_audio_in_media_packet_count", "1234");
        d.put("variable_hangup_after_bridge", "true");
        return json(d);
    }

    private String sofia(String[] t) {
        if (t.length >= 2 && "xmlstatus".equals(t[1])) {
            if (t.length == 2) {
                return """
                        <?xml version="1.0" encoding="ISO-8859-1"?>
                        <profiles>
                        <profile><name>internal</name><type>profile</type><data>sip:mod_sofia@192.168.1.5:5060</data><state>RUNNING (0)</state></profile>
                        <profile><name>external</name><type>profile</type><data>sip:mod_sofia@192.168.1.5:5080</data><state>RUNNING (0)</state></profile>
                        <gateway><name>external::gw1</name><type>gateway</type><data>sip:gw1@10.0.0.1</data><state>REGED</state></gateway>
                        <gateway><name>external::gw2</name><type>gateway</type><data>sip:gw2@10.0.0.2</data><state>NOREG</state></gateway>
                        <alias><name>192.168.1.5</name><type>alias</type><data>internal</data><state>ALIASED</state></alias>
                        </profiles>
                        """;
            }
            if ("gateway".equals(t[2])) {
                String gw1 = gateway("gw1", "REGED", "UP", "10.0.0.1");
                String gw2 = gateway("gw2", "NOREG", "UP", "10.0.0.2");
                if (t.length >= 4) {
                    return "gw1".equals(t[3]) ? gw1 : "gw2".equals(t[3]) ? gw2 : "Invalid Gateway!";
                }
                return "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n<gateways>\n" + gw1 + gw2 + "</gateways>\n";
            }
            if ("profile".equals(t[2]) && t.length >= 4) {
                String profile = t[3];
                if (!"internal".equals(profile) && !"external".equals(profile)) {
                    return "Invalid Profile!";
                }
                if (t.length >= 5 && "reg".equals(t[4])) {
                    String filter = t.length >= 6 ? t[5] : null;
                    StringBuilder sb = new StringBuilder("<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n<profile>\n<registrations>\n");
                    if ("internal".equals(profile)) {
                        for (String user : List.of("1000", "1001")) {
                            if (filter == null || user.contains(filter) || filter.startsWith(user)) {
                                sb.append("<registration><call-id>reg-").append(user).append("</call-id><user>").append(user)
                                        .append("@192.168.1.5</user><contact>\"").append(user).append("\" &lt;sip:").append(user)
                                        .append("@192.168.1.20:5060&gt;</contact><agent>Yealink SIP-T46S</agent>")
                                        .append("<status>Registered(UDP)(unknown) EXP(2099-01-01 00:00:00) EXPSECS(3540)</status>")
                                        .append("<ping-status>Reachable</ping-status><ping-time>0.00</ping-time><host>sim-fs</host>")
                                        .append("<network-ip>192.168.1.20</network-ip><network-port>5060</network-port>")
                                        .append("<sip-auth-user>").append(user).append("</sip-auth-user><sip-auth-realm>192.168.1.5</sip-auth-realm>")
                                        .append("<mwi-account>").append(user).append("@192.168.1.5</mwi-account></registration>\n");
                            }
                        }
                    }
                    return sb.append("</registrations>\n</profile>\n").toString();
                }
                return "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n<profile>\n<profile-info>\n<name>" + profile
                        + "</name>\n<domain-name>N/A</domain-name>\n<auto-start>true</auto-start>\n<sip-ip>192.168.1.5</sip-ip>\n"
                        + "<sip-port>" + ("internal".equals(profile) ? 5060 : 5080) + "</sip-port>\n<dialplan>XML</dialplan>\n"
                        + "<context>" + ("internal".equals(profile) ? "default" : "public") + "</context>\n"
                        + "<calls-in>12</calls-in>\n<calls-out>3</calls-out>\n<registrations>2</registrations>\n</profile-info>\n</profile>\n";
            }
        }
        return "-ERR Usage: sofia ...";
    }

    private static String gateway(String name, String state, String status, String ip) {
        return "<gateway>\n<name>" + name + "</name>\n<profile>external</profile>\n<scheme>Digest</scheme>\n<realm>" + ip
                + "</realm>\n<username>" + name + "user</username>\n<password>yes</password>\n<from>&lt;sip:" + name + "user@"
                + ip + "&gt;</from>\n<proxy>sip:" + ip + "</proxy>\n<context>public</context>\n<expires>3600</expires>\n"
                + "<freq>3600</freq>\n<pingtime>12.5</pingtime>\n<state>" + state + "</state>\n<status>" + status
                + "</status>\n<calls-in>5</calls-in>\n<calls-out>7</calls-out>\n<failed-calls-in>0</failed-calls-in>\n"
                + "<failed-calls-out>1</failed-calls-out>\n</gateway>\n";
    }

    private void heartbeat() {
        long up = Instant.now().getEpochSecond() - startedAt.getEpochSecond();
        for (FakePeer p : heartbeatPeers) {
            if (!p.isOpen()) {
                continue;
            }
            Map<String, String> h = new LinkedHashMap<>();
            h.put("Event-Name", "HEARTBEAT");
            h.put("FreeSWITCH-Version", "1.10.12-release");
            h.put("Uptime-msec", String.valueOf(up * 1000));
            h.put("Session-Count", String.valueOf(channels.size()));
            h.put("Max-Sessions", "1000");
            h.put("Session-Per-Sec", "1");
            h.put("Session-Per-Sec-Last", "1");
            h.put("Session-Per-Sec-Max", "5");
            h.put("Session-Per-Sec-FiveMin", "2");
            h.put("Session-Since-Startup", "1234");
            h.put("Session-Peak-Max", "20");
            h.put("Session-Peak-FiveMin", String.valueOf(channels.size()));
            h.put("Idle-CPU", "97.5");
            p.event(h, null);
        }
    }

    private final String[] samples = {
            "New Channel sofia/internal/10001@192.168.1.10 [%s]",
            "Channel [sofia/internal/10001@192.168.1.10] has been answered",
            "Processing 13800138000 <13800138000>->1001 in context default",
            "sofia/external/gw1 Registration with password=abc123 succeeded",
            "Hangup sofia/internal/10002@192.168.1.10 [CS_EXECUTE] [NORMAL_CLEARING]"};
    private final AtomicInteger logSeq = new AtomicInteger();

    private void emitLogs() {
        for (FakePeer p : logPeers) {
            if (!p.isOpen()) {
                continue;
            }
            int i = logSeq.incrementAndGet();
            int level = i % 7 == 0 ? 3 : i % 5 == 0 ? 4 : i % 3 == 0 ? 7 : 6;
            String text = String.format(samples[i % samples.length], UUID.randomUUID()) + "\n";
            int len = text.getBytes(StandardCharsets.UTF_8).length;
            p.send("Content-Type: log/data\nContent-Length: " + len + "\nLog-Level: " + level
                    + "\nText-Channel: 3\nLog-File: switch_core_state_machine.c\nLog-Func: switch_core_session_run\nLog-Line: "
                    + (100 + i % 500) + "\nUser-Data: \n\n" + text);
        }
    }

    private static String json(Map<String, String> map) {
        StringBuilder sb = new StringBuilder("{");
        boolean first = true;
        for (Map.Entry<String, String> e : map.entrySet()) {
            if (!first) {
                sb.append(',');
            }
            first = false;
            sb.append('"').append(e.getKey()).append("\":\"").append(e.getValue().replace("\\", "\\\\").replace("\"", "\\\""))
                    .append('"');
        }
        return sb.append('}').toString();
    }

    @Override
    public void close() {
        timer.shutdownNow();
        fake.close();
    }

    /** 本地演示：启动后打印端口，ESL 密码 ClueCon。 */
    public static void main(String[] args) throws InterruptedException {
        SimulatedFreeSwitch sim = start(args.length > 0 ? args[0] : "ClueCon");
        System.out.println("SIM_FS_PORT=" + sim.port());
        Thread.currentThread().join();
    }
}
