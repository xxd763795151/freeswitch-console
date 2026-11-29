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
    /** 每条连接上通过 filter Unique-ID 登记的 Channel。 */
    private final Map<FakePeer, java.util.Set<String>> uuidFilters = new ConcurrentHashMap<>();
    /** 模拟的测试呼叫（按 Channel UUID）。 */
    private final Map<String, SimLeg> legs = new ConcurrentHashMap<>();
    /** 终端行为（按 Contact 用户部分），默认接听。 */
    private final Map<String, Behavior> behaviors = new ConcurrentHashMap<>();
    /** 每条连接上通过 filter 登记的其他头过滤（头名 -> 值）。 */
    private final Map<FakePeer, Map<String, java.util.Set<String>>> headerFilters = new ConcurrentHashMap<>();
    /** 每条连接订阅的事件名。 */
    private final Map<FakePeer, java.util.Set<String>> subscriptions = new ConcurrentHashMap<>();
    /** 每条日志连接的日志级别。 */
    private final Map<FakePeer, Integer> logLevels = new ConcurrentHashMap<>();
    private final java.util.Set<String> stoppedProfiles = ConcurrentHashMap.newKeySet();
    private final java.util.Set<String> killedGateways = ConcurrentHashMap.newKeySet();
    private final java.util.Set<String> unloadedModules = ConcurrentHashMap.newKeySet();
    private final java.util.Set<String> siptraceProfiles = ConcurrentHashMap.newKeySet();
    private final AtomicInteger traceSeq = new AtomicInteger();

    /** 测试呼叫中终端的行为。 */
    public enum Behavior {
        /** 接听；放音测试播放完成后由 FreeSWITCH 挂断，桥接测试中 B 端接听后 0.5 秒挂断。 */
        ANSWER,
        /** 接听后保持，直到被 uuid_kill。 */
        HOLD,
        REJECT,
        NO_ANSWER,
        /** 接听，开始播放后终端挂断。 */
        HANGUP_DURING_PLAY
    }

    public void behavior(String user, Behavior behavior) {
        behaviors.put(user, behavior);
    }

    public void resetBehaviors() {
        behaviors.clear();
    }

    /** 测试呼叫中尚未挂断的 Channel。 */
    public java.util.Set<String> liveTestLegs() {
        java.util.Set<String> live = new java.util.HashSet<>();
        legs.forEach((uuid, leg) -> {
            if (!leg.ended) {
                live.add(uuid);
            }
        });
        return live;
    }

    private SimulatedFreeSwitch(String password) {
        this.fake = FakeFreeSwitch.start().password(password).handler(this::handle);
        for (int i = 0; i < 3; i++) {
            addChannel("1000" + i, "1380013800" + i);
        }
        timer.scheduleAtFixedRate(this::heartbeat, 1, 20, TimeUnit.SECONDS);
        timer.scheduleAtFixedRate(this::emitLogs, 1, 1, TimeUnit.SECONDS);
        timer.scheduleAtFixedRate(this::emitSipTrace, 500, 500, TimeUnit.MILLISECONDS);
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
                replyInOrder(peer, () -> peer.apiResponse(output), apiDelayMs);
                return true;
            }
            case "bgapi" -> {
                String jobUuid = cmd.header("Job-UUID");
                replyInOrder(peer, () -> peer.reply("+OK Job-UUID: " + jobUuid, Map.of("Job-UUID", jobUuid)), 0);
                if (cmd.argument().startsWith("originate ")) {
                    originate(peer, jobUuid, cmd.argument());
                    return true;
                }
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
                java.util.Set<String> subs = subscriptions.computeIfAbsent(peer, p -> {
                    p.closeFuture().thenRun(() -> subscriptions.remove(p));
                    return ConcurrentHashMap.newKeySet();
                });
                for (String token : cmd.argument().trim().split("\\s+")) {
                    subs.add(token);
                }
                return false;
            }
            case "log" -> {
                logPeers.add(peer);
                logLevels.put(peer, logLevel(cmd.argument()));
                peer.closeFuture().thenRun(() -> {
                    logPeers.remove(peer);
                    logLevels.remove(peer);
                });
                peer.reply("+OK log level " + cmd.argument() + " [" + logLevels.get(peer) + "]");
                return true;
            }
            case "nolog" -> {
                logPeers.remove(peer);
                return false;
            }
            case "filter" -> {
                String[] a = cmd.argument().trim().split("\\s+");
                java.util.Set<String> set = uuidFilters.computeIfAbsent(peer, p -> {
                    p.closeFuture().thenRun(() -> uuidFilters.remove(p));
                    return ConcurrentHashMap.newKeySet();
                });
                Map<String, java.util.Set<String>> other = headerFilters.computeIfAbsent(peer, p -> {
                    p.closeFuture().thenRun(() -> headerFilters.remove(p));
                    return new ConcurrentHashMap<>();
                });
                if (a.length >= 3 && "delete".equals(a[0]) && "Unique-ID".equals(a[1])) {
                    set.remove(a[2]);
                } else if (a.length >= 3 && "delete".equals(a[0])) {
                    java.util.Set<String> values = other.get(a[1]);
                    if (values != null) {
                        values.remove(a[2]);
                    }
                } else if (a.length >= 2 && "Unique-ID".equals(a[0])) {
                    set.add(a[1]);
                } else if (a.length >= 2) {
                    other.computeIfAbsent(a[0], k -> ConcurrentHashMap.newKeySet()).add(a[1]);
                }
                return false;
            }
            default -> {
                return false;
            }
        }
    }

    /** 每条连接上尚未发出的延迟回复的最晚发出时间（System.nanoTime）。 */
    private final Map<FakePeer, Long> replyQueuedUntil = new ConcurrentHashMap<>();

    /**
     * 与真实 FreeSWITCH 一致按命令顺序回复：模拟慢命令时，后续命令的回复不会越过之前尚未发出的回复
     * （否则客户端按 FIFO 对应回复时会错配）。
     */
    private synchronized void replyInOrder(FakePeer peer, Runnable reply, long delayMs) {
        long now = System.nanoTime();
        long due = Math.max(now + TimeUnit.MILLISECONDS.toNanos(delayMs), replyQueuedUntil.getOrDefault(peer, 0L));
        if (due <= now) {
            reply.run();
            return;
        }
        replyQueuedUntil.put(peer, due);
        timer.schedule(reply, due - now, TimeUnit.NANOSECONDS);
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
                SimLeg leg = t.length > 1 ? legs.get(t[1]) : null;
                if (leg != null && !leg.ended) {
                    hangup(leg, t.length > 2 ? t[2] : "NORMAL_CLEARING", "send_bye");
                    yield "+OK";
                }
                if (t.length > 1 && channels.remove(t[1]) != null) {
                    yield "+OK";
                }
                yield "-ERR No such channel!";
            }
            case "file_exists" -> t.length > 1 && !t[1].contains("missing") ? "true" : "false";
            case "uuid_hold", "uuid_transfer", "uuid_record", "uuid_setvar" -> {
                String uuid = t.length > 1 && !"off".equals(t[1]) ? t[1] : t.length > 2 ? t[2] : "";
                yield channels.containsKey(uuid) ? "+OK" : "-ERR No such channel!";
            }
            case "reloadxml" -> "+OK [Success]";
            case "load" -> {
                String mod = t.length > 1 ? t[t.length - 1] : "";
                yield unloadedModules.remove(mod) || !MODULES.containsKey(mod) && !mod.isEmpty()
                        ? "+OK Reloading XML\n+OK\n" : "-ERR [Module already loaded]\n";
            }
            case "unload", "reload" -> {
                String mod = t.length > 1 ? t[t.length - 1] : "";
                if (!MODULES.containsKey(mod) || unloadedModules.contains(mod)) {
                    yield "-ERR [Module " + mod + " not loaded]\n";
                }
                if ("unload".equals(cmd)) {
                    unloadedModules.add(mod);
                }
                yield "+OK\n";
            }
            case "fsctl" -> t.length > 1 && "last_sps".equals(t[1]) ? "+OK last sps: 1"
                    : t.length >= 2 && "loglevel".equals(t[1]) ? setCoreLogLevel(t) : "+OK";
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
            List<String> rows = new ArrayList<>();
            MODULES.forEach((mod, interfaces) -> {
                if (unloadedModules.contains(mod)) {
                    return;
                }
                for (String iface : interfaces) {
                    String[] ti = iface.split(":", 2);
                    rows.add("{\"type\":\"" + ti[0] + "\",\"name\":\"" + ti[1] + "\",\"ikey\":\"" + mod
                            + "\",\"filename\":\"/usr/lib/freeswitch/mod/" + mod + ".so\"}");
                }
            });
            return "{\"row_count\":" + rows.size() + ",\"rows\":[" + String.join(",", rows) + "]}";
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

    private static final String[] LEVEL_NAMES = {"CONSOLE", "ALERT", "CRIT", "ERR", "WARNING", "NOTICE", "INFO", "DEBUG"};

    /** 模拟加载的模块及其接口（type:name）。 */
    private static final Map<String, List<String>> MODULES = new java.util.TreeMap<>(Map.of(
            "mod_commands", List.of("api:status", "api:version", "api:show", "api:uuid_dump", "api:uuid_exists",
                    "api:uuid_kill", "api:uuid_transfer", "api:uuid_hold", "api:uuid_record", "api:uuid_setvar",
                    "api:reloadxml", "api:fsctl", "api:load", "api:unload", "api:reload", "api:originate",
                    "api:sched_hangup", "api:file_exists", "api:module_exists", "api:uptime", "api:hostname"),
            "mod_sofia", List.of("api:sofia", "endpoint:sofia"),
            "mod_dptools", List.of("application:bridge", "application:playback"),
            "mod_event_socket", List.of("api:event_sink"),
            "mod_xml_curl", List.of("api:xml_curl")));

    private static int logLevel(String argument) {
        String a = argument == null ? "" : argument.trim().toLowerCase();
        return switch (a) {
            case "debug" -> 7;
            case "info" -> 6;
            case "notice" -> 5;
            case "warning" -> 4;
            case "err", "error" -> 3;
            default -> {
                try {
                    yield Integer.parseInt(a);
                } catch (NumberFormatException e) {
                    yield 7;
                }
            }
        };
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

    private boolean gatewayAlive(String name) {
        return ("gw1".equals(name) || "gw2".equals(name)) && !killedGateways.contains(name)
                && !stoppedProfiles.contains("external") && !unloadedModules.contains("mod_sofia");
    }

    private boolean profileAlive(String name) {
        return ("internal".equals(name) || "external".equals(name)) && !stoppedProfiles.contains(name)
                && !unloadedModules.contains("mod_sofia");
    }

    /** sofia profile &lt;name&gt; &lt;action&gt; ... 运行态操作。 */
    private String sofiaProfile(String[] t) {
        String profile = t.length >= 3 ? t[2] : "";
        String action = t.length >= 4 ? t[3] : "";
        String target = t.length >= 5 ? t[4] : "";
        if (!"internal".equals(profile) && !"external".equals(profile)) {
            return "Invalid Profile [" + profile + "]";
        }
        if ("start".equals(action)) {
            return stoppedProfiles.remove(profile) ? profile + " started successfully\n" : "Failure starting " + profile + "\n";
        }
        if (!profileAlive(profile)) {
            return "Invalid Profile [" + profile + "]";
        }
        return switch (action) {
            case "stop" -> {
                stoppedProfiles.add(profile);
                yield "stopping: " + profile + "\n";
            }
            case "restart" -> "Reload XML [Success]\nrestarting: " + profile + "\n";
            case "rescan" -> {
                if ("external".equals(profile)) {
                    killedGateways.clear();
                }
                yield "+OK scan complete\n";
            }
            case "register", "unregister" -> gatewayAlive(target) ? "+OK\n" : "Invalid gateway!\n";
            case "killgw" -> {
                if (!gatewayAlive(target)) {
                    yield "-ERR no such gateway.\n";
                }
                killedGateways.add(target);
                yield "+OK gateway marked for deletion.\n";
            }
            case "flush_inbound_reg" -> "+OK flushing all registrations matching specified call_id\n";
            case "siptrace" -> {
                if ("on".equals(target)) {
                    siptraceProfiles.add(profile);
                    yield "Enabled sip debugging on " + profile + "\n";
                }
                siptraceProfiles.remove(profile);
                yield "Disabled sip debugging on " + profile + "\n";
            }
            default -> "-ERR Usage: sofia profile ...";
        };
    }

    private String sofia(String[] t) {
        if (t.length >= 2 && "profile".equals(t[1])) {
            return sofiaProfile(t);
        }
        if (t.length >= 4 && "global".equals(t[1]) && "siptrace".equals(t[2])) {
            if ("on".equals(t[3])) {
                siptraceProfiles.addAll(List.of("internal", "external"));
            } else {
                siptraceProfiles.clear();
            }
            return "+OK Global siptrace " + t[3] + "\n";
        }
        if (unloadedModules.contains("mod_sofia")) {
            return "-ERR sofia Command not found!";
        }
        if (t.length >= 2 && "xmlstatus".equals(t[1])) {
            if (t.length == 2) {
                StringBuilder sb = new StringBuilder("<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n<profiles>\n");
                if (profileAlive("internal")) {
                    sb.append("<profile><name>internal</name><type>profile</type><data>sip:mod_sofia@192.168.1.5:5060</data><state>RUNNING (0)</state></profile>\n");
                }
                if (profileAlive("external")) {
                    sb.append("<profile><name>external</name><type>profile</type><data>sip:mod_sofia@192.168.1.5:5080</data><state>RUNNING (0)</state></profile>\n");
                }
                if (gatewayAlive("gw1")) {
                    sb.append("<gateway><name>external::gw1</name><type>gateway</type><data>sip:gw1@10.0.0.1</data><state>REGED</state></gateway>\n");
                }
                if (gatewayAlive("gw2")) {
                    sb.append("<gateway><name>external::gw2</name><type>gateway</type><data>sip:gw2@10.0.0.2</data><state>NOREG</state></gateway>\n");
                }
                sb.append("<alias><name>192.168.1.5</name><type>alias</type><data>internal</data><state>ALIASED</state></alias>\n");
                return sb.append("</profiles>\n").toString();
            }
            if ("gateway".equals(t[2])) {
                String gw1 = gatewayAlive("gw1") ? gateway("gw1", "REGED", "UP", "10.0.0.1") : "";
                String gw2 = gatewayAlive("gw2") ? gateway("gw2", "NOREG", "UP", "10.0.0.2") : "";
                if (t.length >= 4) {
                    return "gw1".equals(t[3]) && !gw1.isEmpty() ? gw1 : "gw2".equals(t[3]) && !gw2.isEmpty() ? gw2 : "Invalid Gateway!";
                }
                return "<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n<gateways>\n" + gw1 + gw2 + "</gateways>\n";
            }
            if ("profile".equals(t[2]) && t.length >= 4) {
                String profile = t[3];
                if (!profileAlive(profile)) {
                    return "Invalid Profile!";
                }
                if (t.length >= 5 && "reg".equals(t[4])) {
                    String filter = t.length >= 6 ? t[5] : null;
                    StringBuilder sb = new StringBuilder("<?xml version=\"1.0\" encoding=\"ISO-8859-1\"?>\n<profile>\n<registrations>\n");
                    if ("internal".equals(profile)) {
                        // 与 FreeSWITCH 一致：过滤串只与 Contact 做包含匹配（contact like '%filter%'）
                        for (String reg : List.of(
                                // 同一分机两个 Contact（两部话机）
                                registration("1002", "1002", "reg-1002-a", "192.168.1.30", 5060, "UDP", ""),
                                registration("1002", "1002", "reg-1002-b", "192.168.1.31", 5062, "TCP", ";transport=tcp"),
                                // Contact 用户部分与分机号不同（部分软电话使用随机 Contact 用户）
                                registration("1003", "x7k2q9", "reg-1003", "192.168.1.40", 5060, "UDP", ""))) {
                            String contact = reg.substring(reg.indexOf("<contact>"), reg.indexOf("</contact>"));
                            if (filter == null || contact.contains(filter)) {
                                sb.append(reg);
                            }
                        }
                        for (String user : List.of("1000", "1001")) {
                            if (filter == null || ("sip:" + user + "@192.168.1.20:5060").contains(filter)) {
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

    private static String registration(String user, String contactUser, String callId, String ip, int port,
                                       String transport, String uriParams) {
        return "<registration><call-id>" + callId + "</call-id><user>" + user + "@192.168.1.5</user><contact>\"" + user
                + "\" &lt;sip:" + contactUser + "@" + ip + ":" + port + uriParams + "&gt;</contact><agent>Sim Phone</agent>"
                + "<status>Registered(" + transport + ")(unknown) EXP(2099-01-01 00:00:00) EXPSECS(3540)</status>"
                + "<ping-status>Unknown</ping-status><host>sim-fs</host><network-ip>" + ip + "</network-ip><network-port>"
                + port + "</network-port><sip-auth-user>" + user + "</sip-auth-user><sip-auth-realm>192.168.1.5</sip-auth-realm>"
                + "</registration>\n";
    }

    // ------------------------------------------------------------------ test calls (originate)

    private static final java.util.regex.Pattern ORIGINATION_UUID = java.util.regex.Pattern.compile("origination_uuid=([0-9a-f\\-]{36})");
    private static final java.util.regex.Pattern DIAL_USER = java.util.regex.Pattern.compile("sofia/[^/]+/sips?:([^@]+)@");
    private static final long STEP_MS = 60;

    private static final class SimLeg {
        final String uuid;
        final String user;
        volatile boolean answered;
        volatile boolean ended;
        volatile SimLeg other;

        SimLeg(String uuid, String user) {
            this.uuid = uuid;
            this.user = user;
        }
    }

    /** 模拟 originate：先呼叫 A 端，按终端行为推进；A 接听后执行 playback / loop_playback / bridge。 */
    private void originate(FakePeer jobPeer, String jobUuid, String line) {
        java.util.regex.Matcher um = ORIGINATION_UUID.matcher(line);
        java.util.regex.Matcher dm = DIAL_USER.matcher(line);
        if (!um.find() || !dm.find()) {
            jobResult(jobPeer, jobUuid, line, "-ERR INVALID_URL\n");
            return;
        }
        SimLeg a = new SimLeg(um.group(1), dm.group(1));
        legs.put(a.uuid, a);
        int bridgeAt = line.indexOf("&bridge(");
        SimLeg b = null;
        if (bridgeAt > 0 && um.find(bridgeAt) && dm.find(bridgeAt)) {
            b = new SimLeg(um.group(1), dm.group(1));
            a.other = b;
            b.other = a;
        }
        SimLeg bLeg = b;
        Behavior behavior = behaviors.getOrDefault(a.user, Behavior.ANSWER);
        later(1, () -> emit(a, "CHANNEL_PROGRESS", Map.of()));
        switch (behavior) {
            case REJECT -> later(2, () -> {
                hangup(a, "CALL_REJECTED", "recv_refuse");
                jobResult(jobPeer, jobUuid, line, "-ERR CALL_REJECTED\n");
            });
            case NO_ANSWER -> later(2, () -> {
                hangup(a, "NO_ANSWER", "send_cancel");
                jobResult(jobPeer, jobUuid, line, "-ERR NO_ANSWER\n");
            });
            default -> later(2, () -> {
                if (a.ended) {
                    jobResult(jobPeer, jobUuid, line, "-ERR ORIGINATOR_CANCEL\n");
                    return;
                }
                answer(a);
                jobResult(jobPeer, jobUuid, line, "+OK " + a.uuid + "\n");
                if (bLeg != null) {
                    callB(a, bLeg);
                } else if (behavior != Behavior.HOLD) {
                    play(a, line, behavior);
                }
            });
        }
    }

    private void play(SimLeg a, String line, Behavior behavior) {
        java.util.regex.Matcher lm = java.util.regex.Pattern.compile("&(loop_playback|playback)\\((?:\\+(\\d+) )?([^)]+)\\)").matcher(line);
        if (!lm.find()) {
            return;
        }
        String app = lm.group(1);
        int loops = lm.group(2) == null ? 1 : Integer.parseInt(lm.group(2));
        String file = lm.group(3);
        if (file.contains("missing")) {
            later(1, () -> {
                emit(a, "CHANNEL_EXECUTE_COMPLETE", Map.of("Application", app, "Application-Response", "FILE NOT FOUND"));
                hangup(a, "NORMAL_CLEARING", "send_bye");
            });
            return;
        }
        if (behavior == Behavior.HANGUP_DURING_PLAY) {
            later(1, () -> emit(a, "PLAYBACK_START", Map.of("Playback-File-Path", file)));
            later(2, () -> hangup(a, "NORMAL_CLEARING", "recv_bye"));
            return;
        }
        for (int i = 0; i < loops; i++) {
            later(1 + 2 * i, () -> emit(a, "PLAYBACK_START", Map.of("Playback-File-Path", file)));
            later(2 + 2 * i, () -> emit(a, "PLAYBACK_STOP", Map.of("Playback-File-Path", file, "Playback-Status", "done")));
        }
        later(1 + 2 * loops, () -> emit(a, "CHANNEL_EXECUTE_COMPLETE", Map.of("Application", app, "Application-Response", "FILE PLAYED")));
        later(2 + 2 * loops, () -> hangup(a, "NORMAL_CLEARING", "send_bye"));
    }

    private void callB(SimLeg a, SimLeg b) {
        legs.put(b.uuid, b);
        Behavior behavior = behaviors.getOrDefault(b.user, Behavior.ANSWER);
        later(1, () -> emit(b, "CHANNEL_PROGRESS", Map.of()));
        later(3, () -> {
            if (a.ended || b.ended) {
                return;
            }
            switch (behavior) {
                case REJECT, NO_ANSWER -> {
                    String cause = behavior == Behavior.REJECT ? "CALL_REJECTED" : "NO_ANSWER";
                    b.ended = true;
                    emit(b, "CHANNEL_HANGUP_COMPLETE", Map.of("Hangup-Cause", cause,
                            "variable_sip_hangup_disposition", "recv_refuse"));
                    emit(a, "CHANNEL_EXECUTE_COMPLETE", Map.of("Application", "bridge",
                            "variable_originate_disposition", cause));
                    hangup(a, "NORMAL_CLEARING", "send_bye");
                }
                default -> {
                    answer(b);
                    emit(a, "CHANNEL_BRIDGE", Map.of("Other-Leg-Unique-ID", b.uuid));
                    if (behavior == Behavior.ANSWER) {
                        later(8, () -> hangup(b, "NORMAL_CLEARING", "recv_bye"));
                    }
                }
            }
        });
    }

    private void answer(SimLeg leg) {
        leg.answered = true;
        Map<String, String> c = new LinkedHashMap<>();
        c.put("uuid", leg.uuid);
        c.put("direction", "outbound");
        c.put("created", java.time.LocalDateTime.now().withNano(0).toString().replace('T', ' '));
        c.put("created_epoch", String.valueOf(Instant.now().getEpochSecond()));
        c.put("name", "sofia/internal/sip:" + leg.user + "@sim");
        c.put("state", "CS_EXECUTE");
        c.put("cid_name", "FSConsoleTest");
        c.put("cid_num", "0000");
        c.put("dest", leg.user);
        c.put("read_codec", "PCMA");
        c.put("write_codec", "PCMA");
        c.put("callstate", "ACTIVE");
        c.put("call_uuid", leg.uuid);
        channels.put(leg.uuid, c);
        emit(leg, "CHANNEL_ANSWER", Map.of());
    }

    /** 挂断一条腿；桥接中的另一条腿随之挂断。 */
    private void hangup(SimLeg leg, String cause, String disposition) {
        if (leg.ended) {
            return;
        }
        leg.ended = true;
        channels.remove(leg.uuid);
        emit(leg, "CHANNEL_HANGUP_COMPLETE", Map.of("Hangup-Cause", cause, "variable_sip_hangup_disposition", disposition));
        SimLeg other = leg.other;
        if (other != null && !other.ended && (other.answered || legs.containsKey(other.uuid))) {
            // A 先挂断时，未接听的 B 被取消
            String otherCause = other.answered ? "NORMAL_CLEARING" : "ORIGINATOR_CANCEL";
            other.ended = true;
            channels.remove(other.uuid);
            emit(other, "CHANNEL_HANGUP_COMPLETE", Map.of("Hangup-Cause", otherCause,
                    "variable_sip_hangup_disposition", "send_bye"));
        }
    }

    private void emit(SimLeg leg, String name, Map<String, String> extra) {
        if (leg.ended && !"CHANNEL_HANGUP_COMPLETE".equals(name)) {
            return;
        }
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Event-Name", name);
        h.put("Unique-ID", leg.uuid);
        h.putAll(extra);
        uuidFilters.forEach((peer, set) -> {
            if (peer.isOpen() && set.contains(leg.uuid)) {
                peer.event(h, null);
            }
        });
    }

    /** 按连接订阅的事件与过滤条件（Unique-ID 或其他头，任一匹配即发送）投递事件。 */
    private void deliver(Map<String, String> h) {
        String name = h.get("Event-Name");
        subscriptions.forEach((peer, subs) -> {
            if (!peer.isOpen() || !(subs.contains(name) || subs.contains("ALL"))) {
                return;
            }
            java.util.Set<String> uuids = uuidFilters.get(peer);
            Map<String, java.util.Set<String>> other = headerFilters.get(peer);
            boolean hasFilters = uuids != null && !uuids.isEmpty() || other != null && !other.isEmpty();
            boolean match = !hasFilters || uuids != null && uuids.contains(h.get("Unique-ID"));
            if (!match && other != null) {
                for (Map.Entry<String, java.util.Set<String>> e : other.entrySet()) {
                    String v = h.get(e.getKey());
                    if (v != null && e.getValue().contains(v)) {
                        match = true;
                        break;
                    }
                }
            }
            if (match) {
                peer.event(h, null);
            }
        });
    }

    /**
     * 模拟一次普通呼叫：A 腿（入向）呼入后桥接到 B 腿（出向，Channel-Call-UUID 继承 A 腿），持续 durationMs 后挂断。
     * 发送 CHANNEL_CREATE → … → CHANNEL_DESTROY 事件，供通话追踪测试。
     *
     * @return A 腿 UUID
     */
    public String startCall(String caller, String destination, long durationMs) {
        String a = UUID.randomUUID().toString();
        String b = UUID.randomUUID().toString();
        Map<String, String> base = new LinkedHashMap<>();
        base.put("Caller-Caller-ID-Number", caller);
        base.put("Caller-Destination-Number", destination);
        base.put("Channel-Call-UUID", a);
        base.put("variable_sip_call_id", "trace-" + a.substring(0, 8));
        base.put("variable_sip_auth_password", "secret123");
        java.util.function.BiFunction<String, String, Map<String, String>> ev = (name, uuid) -> {
            Map<String, String> h = new LinkedHashMap<>();
            h.put("Event-Name", name);
            h.put("Unique-ID", uuid);
            h.putAll(base);
            h.put("Call-Direction", uuid.equals(a) ? "inbound" : "outbound");
            h.put("Channel-Name", uuid.equals(a) ? "sofia/internal/" + caller + "@192.168.1.20" : "sofia/gateway/gw1/" + destination);
            return h;
        };
        String aCallId = addChannel(caller, destination);
        Map<String, String> ac = channels.remove(aCallId);
        ac.put("uuid", a);
        ac.put("call_uuid", a);
        channels.put(a, ac);
        timer.schedule(() -> deliver(ev.apply("CHANNEL_CREATE", a)), STEP_MS, TimeUnit.MILLISECONDS);
        timer.schedule(() -> deliver(ev.apply("CHANNEL_CREATE", b)), 2 * STEP_MS, TimeUnit.MILLISECONDS);
        timer.schedule(() -> deliver(ev.apply("CHANNEL_PROGRESS", b)), 3 * STEP_MS, TimeUnit.MILLISECONDS);
        timer.schedule(() -> deliver(ev.apply("CHANNEL_ANSWER", b)), 4 * STEP_MS, TimeUnit.MILLISECONDS);
        timer.schedule(() -> deliver(ev.apply("CHANNEL_ANSWER", a)), 5 * STEP_MS, TimeUnit.MILLISECONDS);
        timer.schedule(() -> {
            Map<String, String> h = ev.apply("CHANNEL_BRIDGE", a);
            h.put("Other-Leg-Unique-ID", b);
            deliver(h);
        }, 6 * STEP_MS, TimeUnit.MILLISECONDS);
        long end = Math.max(durationMs, 7 * STEP_MS);
        timer.schedule(() -> {
            channels.remove(a);
            for (String uuid : List.of(a, b)) {
                Map<String, String> h = ev.apply("CHANNEL_HANGUP", uuid);
                h.put("Hangup-Cause", "NORMAL_CLEARING");
                deliver(h);
                Map<String, String> c = ev.apply("CHANNEL_HANGUP_COMPLETE", uuid);
                c.put("Hangup-Cause", "NORMAL_CLEARING");
                c.put("variable_rtp_audio_in_media_packet_count", "1500");
                c.put("variable_rtp_audio_in_packet_loss_count", "3");
                c.put("variable_rtp_audio_in_jitter_max_variance", "12.5");
                deliver(c);
                deliver(ev.apply("CHANNEL_DESTROY", uuid));
            }
        }, end, TimeUnit.MILLISECONDS);
        return a;
    }

    /** 向基础事件连接发送 sofia::gateway_state 事件。 */
    public void gatewayState(String gateway, String state, String pingStatus, String status, String phrase) {
        Map<String, String> h = new LinkedHashMap<>();
        h.put("Event-Name", "CUSTOM");
        h.put("Event-Subclass", "sofia::gateway_state");
        h.put("Gateway", gateway);
        h.put("State", state);
        h.put("Ping-Status", pingStatus);
        if (status != null) {
            h.put("Status", status);
            h.put("Phrase", phrase);
        }
        heartbeatPeers.forEach(p -> {
            if (p.isOpen()) {
                p.event(h, null);
            }
        });
    }

    /** 当前开启了 siptrace 的 Profile。 */
    public java.util.Set<String> siptraceProfiles() {
        return java.util.Set.copyOf(siptraceProfiles);
    }

    /** 模拟外部（非平台）开启或关闭 siptrace。 */
    public void siptrace(String profile, boolean on) {
        if (on) {
            siptraceProfiles.add(profile);
        } else {
            siptraceProfiles.remove(profile);
        }
    }

    /** 日志连接的日志级别（按连接顺序）。 */
    public List<Integer> logLevels() {
        return new ArrayList<>(logLevels.values());
    }

    /** 核心日志级别，低于 DEBUG(7) 时不产生 siptrace 输出。 */
    private volatile int coreLogLevel = 7;

    public int coreLogLevel() {
        return coreLogLevel;
    }

    public void coreLogLevel(int level) {
        this.coreLogLevel = level;
    }

    /** 对齐 FreeSWITCH 1.10.12：无参数的 fsctl loglevel 会设置 DISABLE(-1)，并非查询。 */
    private String setCoreLogLevel(String[] tokens) {
        int level = -1;
        if (tokens.length > 2) {
            if ("disable".equalsIgnoreCase(tokens[2])) {
                level = -1;
            } else {
                level = java.util.stream.IntStream.range(0, LEVEL_NAMES.length)
                        .filter(i -> LEVEL_NAMES[i].equalsIgnoreCase(tokens[2])).findFirst().orElse(-2);
                if (level == -2) {
                    if (!tokens[2].matches("[0-7]")) {
                        return "-ERR syntax error, log level not set!\n";
                    }
                    level = Integer.parseInt(tokens[2]);
                }
            }
        }
        coreLogLevel = level;
        return "+OK log level: " + (level == -1 ? "DISABLE" : LEVEL_NAMES[level]) + " [" + level + "]\n";
    }

    /**
     * siptrace 开启时，每 0.5 秒为每个开启的 Profile 发送一对 SIP 请求 / 响应。
     * 交替模拟带缩进与尾分隔行的 DEBUG 分片日志，以及无缩进、无尾分隔行的 CONSOLE 整块日志。
     */
    private void emitSipTrace() {
        if (siptraceProfiles.isEmpty() || coreLogLevel < 7) {
            return;
        }
        for (String profile : List.copyOf(siptraceProfiles)) {
            int n = traceSeq.incrementAndGet();
            boolean console = n % 2 == 0;
            int level = console ? 0 : 7;
            String time = java.time.LocalTime.now().toString();
            boolean internal = "internal".equals(profile);
            String remote = internal ? "192.168.1.20" : "10.0.0.1";
            String callId = "sim-trace-" + n + "@" + remote;
            List<String> request = internal
                    ? List.of("REGISTER sip:192.168.1.5 SIP/2.0",
                    "Via: SIP/2.0/UDP " + remote + ":5060;branch=z9hG4bK-" + n,
                    "From: <sip:1000@192.168.1.5>;tag=t" + n, "To: <sip:1000@192.168.1.5>", "Call-ID: " + callId,
                    "CSeq: " + n + " REGISTER", "Contact: <sip:1000@" + remote + ":5060>",
                    "Authorization: Digest username=\"1000\", realm=\"192.168.1.5\", response=\"0123456789abcdef\"",
                    "Content-Length: 0", "")
                    : List.of("OPTIONS sip:gw1@192.168.1.5:5080 SIP/2.0",
                    "v: SIP/2.0/UDP " + remote + ":5060;branch=z9hG4bK-" + n,
                    "f: <sip:gw1@" + remote + ">;tag=t" + n, "t: <sip:gw1@192.168.1.5>", "i: " + callId,
                    "CSeq: " + n + " OPTIONS", "Content-Length: 0", "");
            List<String> response = List.of("SIP/2.0 200 OK", request.get(1), request.get(2), request.get(3) + ";tag=s" + n,
                    request.get(4), request.get(5), "Content-Length: 0", "");
            List<String> events = new ArrayList<>();
            addTrace(events, "recv", remote, time, request, console);
            addTrace(events, "send", remote, time, response, console);
            // 同一 DEBUG 连接还会收到会话日志：多行日志只有首行带前缀（如 Remote SDP），
            // 分片输出时还可能插在报文一行的内容与换行之间。
            int sessionAt = java.util.stream.IntStream.range(0, events.size())
                    .filter(i -> events.get(i).contains(callId)).findFirst().orElse(0);
            String sessionLog = java.time.LocalDate.now() + " " + time + " [DEBUG] sofia.c:7552 Remote SDP:\nv=0\n"
                    + "o=- 1 2 IN IP4 " + remote + "\ns=-\nc=IN IP4 " + remote + "\nt=0 0\nm=audio 4000 RTP/AVP 0\n\n";
            for (FakePeer p : logPeers) {
                int peerLevel = logLevels.getOrDefault(p, 7);
                if (!p.isOpen() || peerLevel < level) {
                    continue;
                }
                for (int i = 0; i < events.size(); i++) {
                    sendLog(p, level, 1, "logger", events.get(i));
                    if (i == sessionAt && peerLevel >= 7) {
                        sendLog(p, 7, 3, "sofia_handle_sip_i_state", sessionLog);
                    }
                }
            }
        }
    }

    private static void sendLog(FakePeer p, int level, int channel, String func, String text) {
        int len = text.getBytes(StandardCharsets.UTF_8).length;
        p.send("Content-Type: log/data\nContent-Length: " + len + "\nLog-Level: " + level + "\nText-Channel: " + channel
                + "\nLog-File: sofia.c\nLog-Func: " + func + "\nLog-Line: 0\nUser-Data: \n\n" + text);
    }

    private static void addTrace(List<String> events, String dir, String remote, String time, List<String> lines, boolean console) {
        String sep = "   ------------------------------------------------------------------------\n";
        int bytes = String.join("\r\n", lines).length();
        String header = dir + " " + bytes + " bytes " + ("recv".equals(dir) ? "from" : "to") + " udp/[" + remote + "]:5060 at "
                + time + ":\n";
        if (console) {
            events.add(header + sep.stripLeading() + String.join("\n", lines) + "\n");
            return;
        }
        events.add(header);
        events.add(sep);
        for (String l : lines) {
            events.add("   " + l);
            events.add("\n");
        }
        events.add(sep);
    }

    private void jobResult(FakePeer peer, String jobUuid, String command, String body) {
        if (peer.isOpen()) {
            peer.event(Map.of("Event-Name", "BACKGROUND_JOB", "Job-UUID", jobUuid, "Job-Command", "originate"), body);
        }
    }

    private void later(int steps, Runnable r) {
        timer.schedule(() -> {
            try {
                r.run();
            } catch (RuntimeException e) {
                e.printStackTrace();
            }
        }, steps * STEP_MS, TimeUnit.MILLISECONDS);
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
