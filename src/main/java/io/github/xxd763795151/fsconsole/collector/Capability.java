package io.github.xxd763795151.fsconsole.collector;

import java.util.List;

/**
 * 平台功能依赖的节点能力。判断依据是连接后探测到的已加载模块与 API 命令（show modules），
 * 不为探测而执行任何会改变运行状态的命令。
 */
public enum Capability {
    BASIC_QUERY("基础状态查询", List.of("status", "version", "show"), List.of()),
    CHANNEL_QUERY("Channel 查询与详情", List.of("show", "uuid_dump", "uuid_exists"), List.of()),
    CALL_CONTROL("通话控制（挂断/转接/保持/录音/变量）",
            List.of("uuid_kill", "uuid_transfer", "uuid_hold", "uuid_record", "uuid_setvar"), List.of()),
    RELOADXML("重新加载 XML", List.of("reloadxml"), List.of()),
    FSCTL("运行参数查询 fsctl", List.of("fsctl"), List.of()),
    MODULE_CONTROL("模块加载 / 卸载 / 重载", List.of("load", "unload", "reload"), List.of()),
    SOFIA("Sofia SIP（Profile / 网关 / 注册查询）", List.of("sofia"), List.of("mod_sofia")),
    SOFIA_CONTROL("Profile / 网关运行态操作、注册清理", List.of("sofia"), List.of("mod_sofia")),
    SIP_TRACE("SIP Trace", List.of("sofia"), List.of("mod_sofia")),
    SIP_TEST("SIP 终端测试（originate）", List.of("originate", "uuid_kill", "sched_hangup"), List.of("mod_dptools")),
    FILE_CHECK("终端测试本地音频预检 file_exists", List.of("file_exists"), List.of()),
    HTTP_AUDIO("终端测试 HTTP 音频", List.of(), List.of("mod_http_cache"));

    private final String label;
    private final List<String> apis;
    private final List<String> modules;

    Capability(String label, List<String> apis, List<String> modules) {
        this.label = label;
        this.apis = apis;
        this.modules = modules;
    }

    public String label() {
        return label;
    }

    public List<String> apis() {
        return apis;
    }

    public List<String> modules() {
        return modules;
    }

    public enum Status { SUPPORTED, UNSUPPORTED, UNKNOWN }
}
