package io.github.xxd763795151.fsconsole.system.setting;

/**
 * 可在「系统设置」页面调整的运维参数。值以字符串存储于 sys_setting，未配置时取默认值。
 */
public enum Setting {

    // ESL 连接
    ESL_DEFAULT_CONNECT_TIMEOUT_MS("esl.defaultConnectTimeoutMs", "ESL", "新节点默认连接超时(毫秒)", Type.INT, "5000", 500, 60000, Apply.IMMEDIATE),
    ESL_DEFAULT_COMMAND_TIMEOUT_MS("esl.defaultCommandTimeoutMs", "ESL", "新节点默认命令超时(毫秒)", Type.INT, "15000", 1000, 120000, Apply.IMMEDIATE),
    ESL_RECONNECT_MAX_DELAY_SEC("esl.reconnectMaxDelaySec", "ESL", "自动重连最大退避间隔(秒)", Type.INT, "60", 5, 600, Apply.RECONNECT),
    ESL_EVENT_QUEUE_CAPACITY("esl.eventQueueCapacity", "ESL", "事件处理队列上限(超出丢弃)", Type.INT, "10000", 100, 200000, Apply.RECONNECT),

    // 调度与限流
    DISPATCH_NODE_CONCURRENCY("dispatch.nodeConcurrency", "调度限流", "单节点命令并发数", Type.INT, "2", 1, 16, Apply.IMMEDIATE),
    DISPATCH_NODE_HEAVY_CONCURRENCY("dispatch.nodeHeavyConcurrency", "调度限流", "单节点重查询并发数", Type.INT, "1", 1, 4, Apply.IMMEDIATE),
    DISPATCH_GLOBAL_CONCURRENCY("dispatch.globalConcurrency", "调度限流", "全局命令并发数", Type.INT, "32", 1, 512, Apply.IMMEDIATE),
    DISPATCH_NODE_QUEUE_CAPACITY("dispatch.nodeQueueCapacity", "调度限流", "单节点命令队列上限", Type.INT, "200", 10, 5000, Apply.IMMEDIATE),
    DISPATCH_MAX_RESULT_CHARS("dispatch.maxResultChars", "调度限流", "单次命令结果最大字符数(超出截断)", Type.INT, "2000000", 10000, 20000000, Apply.IMMEDIATE),

    // 采集周期
    COLLECT_STATUS_SEC("collect.statusIntervalSec", "采集策略", "基础状态采集周期(秒)", Type.INT, "30", 5, 3600, Apply.IMMEDIATE),
    COLLECT_COUNT_SEC("collect.countIntervalSec", "采集策略", "Channel/Call 计数采集周期(秒)", Type.INT, "15", 5, 3600, Apply.IMMEDIATE),
    COLLECT_SOFIA_SEC("collect.sofiaIntervalSec", "采集策略", "Sofia Profile 采集周期(秒)", Type.INT, "60", 10, 3600, Apply.IMMEDIATE),
    COLLECT_GATEWAY_SEC("collect.gatewayIntervalSec", "采集策略", "Gateway 状态采集周期(秒)", Type.INT, "60", 10, 3600, Apply.IMMEDIATE),

    // 查询缓存
    CACHE_STATUS_SEC("cache.statusTtlSec", "查询缓存", "基础状态缓存(秒)", Type.INT, "10", 0, 300, Apply.IMMEDIATE),
    CACHE_COUNT_SEC("cache.countTtlSec", "查询缓存", "Channel/Call 计数缓存(秒)", Type.INT, "5", 0, 300, Apply.IMMEDIATE),
    CACHE_CHANNEL_LIST_SEC("cache.channelListTtlSec", "查询缓存", "完整 Channel 列表缓存(秒)", Type.INT, "3", 0, 60, Apply.IMMEDIATE),
    CACHE_SOFIA_SEC("cache.sofiaTtlSec", "查询缓存", "Sofia Profile 缓存(秒)", Type.INT, "20", 0, 300, Apply.IMMEDIATE),
    CACHE_GATEWAY_SEC("cache.gatewayTtlSec", "查询缓存", "Gateway 状态缓存(秒)", Type.INT, "20", 0, 300, Apply.IMMEDIATE),
    CACHE_REGISTRATION_SEC("cache.registrationTtlSec", "查询缓存", "SIP 注册查询缓存(秒)", Type.INT, "10", 0, 300, Apply.IMMEDIATE),
    CACHE_MODULE_SEC("cache.moduleTtlSec", "查询缓存", "模块列表缓存(秒)", Type.INT, "60", 0, 3600, Apply.IMMEDIATE),

    // 实时日志
    LOG_BUFFER_LINES("log.bufferLines", "实时日志", "每节点日志缓存条数", Type.INT, "2000", 100, 20000, Apply.IMMEDIATE),
    LOG_MAX_LINES_PER_SEC("log.maxLinesPerSec", "实时日志", "每节点最大输出速率(行/秒)", Type.INT, "500", 10, 10000, Apply.IMMEDIATE),
    LOG_MAX_SESSION_MINUTES("log.maxSessionMinutes", "实时日志", "单次查看自动停止时间(分钟)", Type.INT, "30", 1, 720, Apply.IMMEDIATE),
    LOG_MASK_PHONE("log.maskPhone", "实时日志", "日志中电话号码脱敏", Type.BOOL, "true", 0, 0, Apply.IMMEDIATE),

    // 通话控制
    CALL_SETVAR_WHITELIST("call.setvarWhitelist", "通话控制", "允许修改的 Channel 变量(逗号分隔)", Type.LIST,
            "hangup_after_bridge,continue_on_fail,park_after_bridge,transfer_after_bridge,playback_terminators,"
                    + "record_stereo,RECORD_STEREO,call_timeout,ringback,transfer_ringback,custom_tag", 0, 0, Apply.IMMEDIATE),
    CALL_RECORDING_DIR("call.recordingDir", "通话控制", "录音文件目录(FreeSWITCH 主机上的路径)", Type.STRING,
            "/var/lib/freeswitch/recordings", 0, 0, Apply.IMMEDIATE),

    // SIP 终端测试
    SIP_TEST_NODE_CONCURRENCY("sipTest.nodeConcurrency", "SIP 终端测试", "单节点同时进行的测试数", Type.INT, "2", 1, 20, Apply.IMMEDIATE),
    SIP_TEST_GLOBAL_CONCURRENCY("sipTest.globalConcurrency", "SIP 终端测试", "全局同时进行的测试数", Type.INT, "10", 1, 200, Apply.IMMEDIATE),
    SIP_TEST_MAX_LOOPS("sipTest.maxLoops", "SIP 终端测试", "最大播放次数", Type.INT, "100", 1, 1000, Apply.IMMEDIATE),
    SIP_TEST_MAX_DURATION_SEC("sipTest.maxDurationSec", "SIP 终端测试", "最大测试时长上限(秒)", Type.INT, "600", 30, 7200, Apply.IMMEDIATE),
    SIP_TEST_MAX_RING_TIMEOUT_SEC("sipTest.maxRingTimeoutSec", "SIP 终端测试", "振铃超时上限(秒)", Type.INT, "60", 5, 300, Apply.IMMEDIATE),
    SIP_TEST_CALLER_ID_NUMBER("sipTest.callerIdNumber", "SIP 终端测试", "测试主叫号码", Type.STRING, "0000", 0, 0, Apply.IMMEDIATE),
    SIP_TEST_CALLER_ID_NAME("sipTest.callerIdName", "SIP 终端测试", "测试主叫名称", Type.STRING, "FSConsoleTest", 0, 0, Apply.IMMEDIATE),

    // 运行态控制
    MODULE_PROTECTED("module.protected", "运行态控制", "禁止卸载/重载的模块(逗号分隔；mod_event_socket、mod_commands 始终受保护)",
            Type.LIST, "mod_sofia,mod_dptools", 0, 0, Apply.IMMEDIATE),
    CONTROL_OP_TIMEOUT_SEC("control.opTimeoutSec", "运行态控制", "Profile / 网关 / 模块操作等待超时(秒)", Type.INT, "60", 10, 300, Apply.IMMEDIATE),

    // 诊断工具
    DIAGNOSE_MAX_COMMANDS("diagnose.maxCommands", "诊断工具", "单次诊断最多执行的命令数", Type.INT, "8", 1, 20, Apply.IMMEDIATE),
    DIAGNOSE_MAX_DURATION_SEC("diagnose.maxDurationSec", "诊断工具", "单次诊断最长执行时间(秒)", Type.INT, "30", 5, 120, Apply.IMMEDIATE),
    DIAGNOSE_MAX_RESULT_CHARS("diagnose.maxResultChars", "诊断工具", "单次诊断返回数据上限(字符)", Type.INT, "200000", 10000, 2000000, Apply.IMMEDIATE),
    DIAGNOSE_KEY_MODULES("diagnose.keyModules", "诊断工具", "健康检查关注的关键模块(逗号分隔)", Type.LIST,
            "mod_sofia,mod_commands,mod_dptools,mod_event_socket", 0, 0, Apply.IMMEDIATE),

    // 批量任务
    TASK_MAX_CONCURRENT_NODES("task.maxConcurrentNodes", "批量任务", "单个任务最大并发节点数", Type.INT, "5", 1, 50, Apply.IMMEDIATE),
    TASK_MAX_NODES("task.maxNodesPerTask", "批量任务", "单个任务最多目标节点数", Type.INT, "100", 1, 1000, Apply.IMMEDIATE),
    TASK_MAX_ACTIVE("task.maxActiveTasks", "批量任务", "同时执行的任务数上限", Type.INT, "20", 1, 200, Apply.IMMEDIATE),
    TASK_ITEM_TIMEOUT_SEC("task.itemTimeoutSec", "批量任务", "单节点执行超时(秒)", Type.INT, "30", 5, 600, Apply.IMMEDIATE),
    TASK_TIMEOUT_SEC("task.timeoutSec", "批量任务", "单个任务总超时(秒)", Type.INT, "600", 30, 7200, Apply.IMMEDIATE),
    TASK_MAX_RESULT_CHARS("task.maxResultChars", "批量任务", "单节点保存的结果上限(字符)", Type.INT, "64000", 1000, 1000000, Apply.IMMEDIATE),

    // 告警
    ALARM_EVAL_INTERVAL_SEC("alarm.evalIntervalSec", "告警", "告警评估周期(秒)", Type.INT, "15", 5, 300, Apply.IMMEDIATE),

    // 通话追踪
    CHANNEL_TRACE_MAX_SESSIONS_PER_NODE("channelTrace.maxSessionsPerNode", "通话追踪", "单节点同时进行的追踪数", Type.INT, "5", 1, 50, Apply.IMMEDIATE),
    CHANNEL_TRACE_MAX_SESSIONS("channelTrace.maxSessionsGlobal", "通话追踪", "全局同时进行的追踪数", Type.INT, "20", 1, 200, Apply.IMMEDIATE),
    CHANNEL_TRACE_DEFAULT_MINUTES("channelTrace.defaultDurationMin", "通话追踪", "默认追踪时长(分钟)", Type.INT, "10", 1, 120, Apply.IMMEDIATE),
    CHANNEL_TRACE_MAX_MINUTES("channelTrace.maxDurationMin", "通话追踪", "最长追踪时长(分钟)", Type.INT, "60", 1, 720, Apply.IMMEDIATE),
    CHANNEL_TRACE_MAX_EVENTS("channelTrace.maxEventsPerSession", "通话追踪", "单个追踪保留的事件数", Type.INT, "2000", 100, 20000, Apply.IMMEDIATE),
    CHANNEL_TRACE_MAX_CHANNELS("channelTrace.maxFollowedChannels", "通话追踪", "单个追踪最多跟随的 Channel 数", Type.INT, "50", 1, 1000, Apply.IMMEDIATE),
    CHANNEL_TRACE_MAX_EVENT_CHARS("channelTrace.maxEventChars", "通话追踪", "单个事件保留的最大字符数", Type.INT, "16000", 1000, 200000, Apply.IMMEDIATE),
    CHANNEL_TRACE_RETAIN_MINUTES("channelTrace.endedRetainMin", "通话追踪", "结束后在内存中保留(分钟)", Type.INT, "30", 1, 720, Apply.IMMEDIATE),

    // SIP Trace
    SIP_TRACE_DEFAULT_LEASE_MIN("sipTrace.defaultLeaseMin", "SIP Trace", "默认租约(分钟，到期自动关闭)", Type.INT, "5", 1, 30, Apply.IMMEDIATE),
    SIP_TRACE_MAX_SESSION_MIN("sipTrace.maxSessionMin", "SIP Trace", "单个会话最长时间(分钟，含续期)", Type.INT, "60", 1, 720, Apply.IMMEDIATE),
    SIP_TRACE_MAX_NODES("sipTrace.maxNodes", "SIP Trace", "同时开启 SIP Trace 的节点数", Type.INT, "2", 1, 20, Apply.IMMEDIATE),
    SIP_TRACE_MAX_SESSIONS_PER_NODE("sipTrace.maxSessionsPerNode", "SIP Trace", "单节点同时进行的会话数", Type.INT, "5", 1, 50, Apply.IMMEDIATE),
    SIP_TRACE_BUFFER_MESSAGES("sipTrace.bufferMessages", "SIP Trace", "每节点缓存的 SIP 消息数", Type.INT, "3000", 100, 50000, Apply.IMMEDIATE),
    SIP_TRACE_MAX_MESSAGE_CHARS("sipTrace.maxMessageChars", "SIP Trace", "单条 SIP 消息保留的最大字符数", Type.INT, "8000", 1000, 65000, Apply.IMMEDIATE),
    SIP_TRACE_MAX_PER_SEC("sipTrace.maxMessagesPerSec", "SIP Trace", "每节点最大捕获速率(条/秒)", Type.INT, "200", 10, 5000, Apply.IMMEDIATE),
    SIP_TRACE_RETAIN_MINUTES("sipTrace.endedRetainMin", "SIP Trace", "会话结束后消息在内存中保留(分钟)", Type.INT, "30", 1, 720, Apply.IMMEDIATE),

    // 监控
    METRIC_QUEUE_CAPACITY("metric.queueCapacity", "监控", "监控写入队列上限(满时丢弃最旧采样)", Type.INT, "10000", 100, 200000, Apply.RESTART),

    // 数据保留
    RETENTION_AUDIT_DAYS("retention.auditDays", "数据保留", "操作审计保留(天)", Type.INT, "90", 1, 3650, Apply.IMMEDIATE),
    RETENTION_COMMAND_DAYS("retention.commandHistoryDays", "数据保留", "命令历史保留(天)", Type.INT, "90", 1, 3650, Apply.IMMEDIATE),
    RETENTION_METRIC_DAYS("retention.metricDays", "数据保留", "监控指标保留(天)", Type.INT, "7", 1, 365, Apply.IMMEDIATE),
    RETENTION_CONN_LOG_DAYS("retention.connLogDays", "数据保留", "连接状态记录保留(天)", Type.INT, "30", 1, 365, Apply.IMMEDIATE),
    RETENTION_SIP_TEST_DAYS("retention.sipTestDays", "数据保留", "终端测试记录保留(天)", Type.INT, "90", 1, 3650, Apply.IMMEDIATE),
    RETENTION_TASK_DAYS("retention.taskDays", "数据保留", "已结束运维任务保留(天)", Type.INT, "30", 1, 3650, Apply.IMMEDIATE),
    RETENTION_ALARM_DAYS("retention.alarmDays", "数据保留", "已恢复告警与维护记录保留(天)", Type.INT, "30", 1, 3650, Apply.IMMEDIATE),
    RETENTION_SIP_TRACE_DAYS("retention.sipTraceDays", "数据保留", "已结束 SIP Trace 会话记录保留(天)", Type.INT, "30", 1, 3650, Apply.IMMEDIATE),
    RETENTION_BATCH_SIZE("retention.batchSize", "数据保留", "清理每批删除条数", Type.INT, "1000", 100, 10000, Apply.IMMEDIATE),
    RETENTION_HOUR("retention.hour", "数据保留", "每日清理时间(小时 0-23)", Type.INT, "3", 0, 23, Apply.IMMEDIATE);

    public enum Type { INT, BOOL, STRING, LIST }

    /** 修改后的生效方式。 */
    public enum Apply { IMMEDIATE, RECONNECT, RESTART }

    private final String key;
    private final String category;
    private final String label;
    private final Type type;
    private final String defaultValue;
    private final long min;
    private final long max;
    private final Apply apply;

    Setting(String key, String category, String label, Type type, String defaultValue, long min, long max, Apply apply) {
        this.key = key;
        this.category = category;
        this.label = label;
        this.type = type;
        this.defaultValue = defaultValue;
        this.min = min;
        this.max = max;
        this.apply = apply;
    }

    public String key() {
        return key;
    }

    public String category() {
        return category;
    }

    public String label() {
        return label;
    }

    public Type type() {
        return type;
    }

    public String defaultValue() {
        return defaultValue;
    }

    public long min() {
        return min;
    }

    public long max() {
        return max;
    }

    public Apply apply() {
        return apply;
    }

    public static Setting byKey(String key) {
        for (Setting s : values()) {
            if (s.key.equals(key)) {
                return s;
            }
        }
        return null;
    }
}
