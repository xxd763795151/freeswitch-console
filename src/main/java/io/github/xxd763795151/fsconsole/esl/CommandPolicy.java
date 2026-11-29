package io.github.xxd763795151.fsconsole.esl;

import io.github.xxd763795151.fsconsole.common.Validators;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 命令风险分级（白名单）。未登记的命令一律按高风险处理；可执行 Shell 或任意脚本、
 * 可嵌套调用其他 API 的命令一律禁止。
 */
public final class CommandPolicy {

    private static final Set<String> FORBIDDEN = Set.of(
            "system", "bg_system", "spawn", "bg_spawn", "spawn_stream",
            "lua", "luarun", "perl", "perlrun", "python", "pyrun", "jsrun", "js", "jsapi",
            "eval", "expand", "sched_api", "xml_wrap", "json", "bgapi", "api");

    private static final Set<String> READ = Set.of(
            "status", "version", "uptime", "hostname", "help", "module_exists", "uuid_dump", "uuid_getvar",
            "uuid_exists", "uuid_buglist", "global_getvar", "sofia_contact", "sofia_username_of",
            "sofia_presence_data", "sofia_count_reg", "list_users", "user_exists", "domain_exists", "group_call",
            "acl", "db_cache", "strftime", "strepoch", "strmicroepoch", "md5", "console_complete", "regex",
            "interface_ip", "limit_usage", "limit_status", "file_exists");

    /** 一般状态变更 → 额外所需功能权限。 */
    private static final Map<String, Set<String>> CHANGE = Map.ofEntries(
            Map.entry("uuid_kill", Set.of("call:hangup")),
            Map.entry("uuid_transfer", Set.of("call:transfer")),
            Map.entry("uuid_setvar", Set.of("call:setvar")),
            Map.entry("uuid_setvar_multi", Set.of("call:setvar")),
            Map.entry("uuid_hold", Set.of("call:control")),
            Map.entry("uuid_record", Set.of("call:control")),
            Map.entry("uuid_park", Set.of("call:control")),
            Map.entry("uuid_break", Set.of("call:control")),
            Map.entry("uuid_broadcast", Set.of("call:control")),
            Map.entry("uuid_send_dtmf", Set.of("call:control")),
            Map.entry("uuid_answer", Set.of("call:control")),
            Map.entry("uuid_pre_answer", Set.of("call:control")),
            Map.entry("uuid_bridge", Set.of("call:control")),
            Map.entry("uuid_deflect", Set.of("call:control")),
            Map.entry("uuid_displace", Set.of("call:control")),
            Map.entry("uuid_flush_dtmf", Set.of("call:control")),
            Map.entry("uuid_phone_event", Set.of("call:control")),
            Map.entry("uuid_media", Set.of("call:control")),
            Map.entry("uuid_media_reneg", Set.of("call:control")),
            Map.entry("uuid_simplify", Set.of("call:control")),
            Map.entry("uuid_audio", Set.of("call:control")),
            Map.entry("uuid_jitterbuffer", Set.of("call:control")),
            Map.entry("uuid_debug_media", Set.of("call:control")),
            Map.entry("uuid_session_heartbeat", Set.of("call:control")),
            Map.entry("reloadxml", Set.of()),
            Map.entry("reloadacl", Set.of()),
            Map.entry("log", Set.of()),
            Map.entry("load", Set.of("module:load")));

    /** 高风险状态变更 → 额外所需功能权限（另需 command:dangerous）。 */
    private static final Map<String, Set<String>> HIGH = Map.of(
            "unload", Set.of("module:unload"),
            "reload", Set.of("module:load", "module:unload"),
            "hupall", Set.of("call:hangup"),
            "originate", Set.of(),
            "getenv", Set.of());

    // fsctl loglevel 无参数时在部分版本中会设置 DISABLE，不能归为只读。
    private static final Set<String> FSCTL_READ = Set.of("sps", "max_sessions", "debug_level",
            "last_sps", "min_idle_cpu", "max_dtmf_duration", "min_dtmf_duration", "default_dtmf_duration");
    private static final Set<String> FSCTL_CHANGE = Set.of("loglevel", "debug_level", "flush_db_handles",
            "calibrate_clock", "debug_sql");
    public static final String PROFILE_CONTROL = "profile:control";
    public static final String GATEWAY_CONTROL = "gateway:control";
    public static final String REGISTRATION_CONTROL = "registration:control";
    public static final String TRACE_CONTROL = "trace:control";

    private CommandPolicy() {
    }

    public static CommandRisk classify(String commandLine) {
        if (commandLine == null || commandLine.isBlank()) {
            return forbidden("", "命令不能为空");
        }
        if (Validators.hasControlChars(commandLine)) {
            return forbidden("", "命令不能包含换行或控制字符");
        }
        if (Validators.hasExpansion(commandLine)) {
            return forbidden("", "命令不能包含变量展开 / API 展开表达式");
        }
        String[] t = commandLine.trim().split("\\s+");
        String name = t[0].toLowerCase(Locale.ROOT);
        if (FORBIDDEN.contains(name)) {
            return forbidden(name, "该命令可执行 Shell、脚本或嵌套调用其他 API，禁止通过控制台执行");
        }
        if ("show".equals(name)) {
            return show(t);
        }
        if ("sofia".equals(name)) {
            return sofia(t);
        }
        if ("fsctl".equals(name)) {
            return fsctl(t);
        }
        if ("nat_map".equals(name)) {
            boolean status = t.length >= 2 && "status".equalsIgnoreCase(t[1]);
            return status ? read(name, false) : high(name, Set.of(), "修改 NAT 映射");
        }
        if (READ.contains(name)) {
            return read(name, false);
        }
        Set<String> changePerms = CHANGE.get(name);
        if (changePerms != null) {
            return new CommandRisk(name, RiskLevel.CHANGE, changePerms, false, "会改变 FreeSWITCH 运行状态");
        }
        Set<String> highPerms = HIGH.get(name);
        if (highPerms != null) {
            return high(name, highPerms, "可能中断正在进行的业务");
        }
        return high(name, Set.of(), "未登记的命令按高风险处理");
    }

    private static CommandRisk show(String[] t) {
        String sub = t.length >= 2 ? t[1].toLowerCase(Locale.ROOT) : "";
        boolean count = t.length >= 3 && "count".equalsIgnoreCase(t[2]);
        boolean heavy = !count && Set.of("channels", "calls", "detailed_channels", "detailed_calls", "bridged_calls",
                "detailed_bridged_calls", "registrations", "tasks", "complete", "nat_map").contains(sub);
        return read("show", heavy);
    }

    private static CommandRisk sofia(String[] t) {
        String sub = t.length >= 2 ? t[1].toLowerCase(Locale.ROOT) : "";
        switch (sub) {
            case "status", "xmlstatus" -> {
                boolean heavy = false;
                for (String s : t) {
                    if ("reg".equalsIgnoreCase(s)) {
                        heavy = true;
                    }
                }
                return read("sofia", heavy);
            }
            case "help", "" -> {
                return read("sofia", false);
            }
            case "profile" -> {
                return sofiaProfile(t);
            }
            case "global" -> {
                String action = t.length >= 3 ? t[2].toLowerCase(Locale.ROOT) : "";
                return switch (action) {
                    case "siptrace", "capture", "debug" -> sofiaChange(TRACE_CONTROL, "修改 Sofia 全局跟踪 / 调试设置");
                    case "watchdog" -> sofiaChange(PROFILE_CONTROL, "修改 Sofia 全局 watchdog 设置");
                    case "standby" -> high("sofia", Set.of(PROFILE_CONTROL), "standby 会使全部 Profile 停止接受新呼叫");
                    default -> high("sofia", Set.of(), "未登记的 sofia global 操作按高风险处理");
                };
            }
            case "loglevel", "tracelevel" -> {
                return sofiaChange(TRACE_CONTROL, "修改 Sofia 日志 / 跟踪级别");
            }
            default -> {
                return high("sofia", Set.of(), "未登记的 sofia 操作按高风险处理");
            }
        }
    }

    /** sofia profile &lt;name&gt; &lt;action&gt; [target ...]：操作全部网关 / 全部注册的形式按高风险处理。 */
    private static CommandRisk sofiaProfile(String[] t) {
        String action = t.length >= 4 ? t[3].toLowerCase(Locale.ROOT) : "";
        String target = t.length >= 5 ? t[4].toLowerCase(Locale.ROOT) : "";
        boolean allTargets = target.isEmpty() || "all".equals(target) || "_all_".equals(target);
        switch (action) {
            case "start" -> {
                return sofiaChange(PROFILE_CONTROL, "启动 Profile");
            }
            case "stop", "restart" -> {
                return high("sofia", Set.of(PROFILE_CONTROL), "Profile " + action + " 会中断该 Profile 上的全部 SIP 业务");
            }
            case "rescan", "watchdog" -> {
                return sofiaChange(PROFILE_CONTROL, "重新扫描 Profile 配置 / 修改 watchdog");
            }
            case "gwlist" -> {
                return read("sofia", false);
            }
            case "register", "unregister", "killgw", "startgw" -> {
                return allTargets
                        ? high("sofia", Set.of(GATEWAY_CONTROL), action + " 未指定单个网关，将作用于该 Profile 的全部网关")
                        : sofiaChange(GATEWAY_CONTROL, "改变网关运行状态");
            }
            case "flush_inbound_reg", "check_sync" -> {
                boolean reboot = false;
                for (int i = 4; i < t.length; i++) {
                    if ("reboot".equalsIgnoreCase(t[i])) {
                        reboot = true;
                    }
                }
                return target.isEmpty() || reboot
                        ? high("sofia", Set.of(REGISTRATION_CONTROL), action + " 未指定目标或要求终端重启，将影响全部注册终端")
                        : sofiaChange(REGISTRATION_CONTROL, "清理 / 同步指定的 SIP 注册");
            }
            case "siptrace", "capture" -> {
                return sofiaChange(TRACE_CONTROL, "开启 / 关闭 Profile 的 SIP 跟踪");
            }
            default -> {
                return high("sofia", Set.of(), "未登记的 sofia profile 操作按高风险处理");
            }
        }
    }

    private static CommandRisk fsctl(String[] t) {
        String sub = t.length >= 2 ? t[1].toLowerCase(Locale.ROOT) : "";
        boolean noArg = t.length == 2;
        if ("loglevel".equals(sub) && noArg) {
            return new CommandRisk("fsctl", RiskLevel.CHANGE, Set.of(), false,
                    "fsctl loglevel 不带参数可能禁用整个 FreeSWITCH 进程的日志，并非只读查询");
        }
        if ("last_sps".equals(sub) || noArg && FSCTL_READ.contains(sub)) {
            return read("fsctl", false);
        }
        if (FSCTL_CHANGE.contains(sub)) {
            return new CommandRisk("fsctl", RiskLevel.CHANGE, Set.of(), false, "修改 FreeSWITCH 运行参数");
        }
        return high("fsctl", Set.of(), "fsctl " + sub + " 可能影响整个 FreeSWITCH 进程（含关闭、暂停、挂断全部通话）");
    }

    private static CommandRisk read(String name, boolean heavy) {
        return new CommandRisk(name, RiskLevel.READ, Set.of(), heavy, heavy ? "较重查询，按需执行" : "只读查询");
    }

    private static CommandRisk sofiaChange(String perm, String reason) {
        return new CommandRisk("sofia", RiskLevel.CHANGE, Set.of(perm), false, reason);
    }

    private static CommandRisk high(String name, Set<String> perms, String reason) {
        return new CommandRisk(name, RiskLevel.HIGH, perms, false, reason);
    }

    private static CommandRisk forbidden(String name, String reason) {
        return new CommandRisk(name, RiskLevel.FORBIDDEN, Set.of(), false, reason);
    }
}
