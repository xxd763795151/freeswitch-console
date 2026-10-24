package io.github.xxd763795151.fsconsole.esl;

import io.github.xxd763795151.esl.command.LogLevel;
import io.github.xxd763795151.esl.connection.EslResources;
import io.github.xxd763795151.esl.dispatch.BackpressureStrategy;
import io.github.xxd763795151.esl.dispatch.DispatchMode;
import io.github.xxd763795151.esl.dispatch.DispatchOptions;
import io.github.xxd763795151.esl.inbound.InboundClient;
import io.github.xxd763795151.esl.metrics.EslMetrics;
import io.github.xxd763795151.esl.reconnect.DisconnectedCommandPolicy;
import io.github.xxd763795151.esl.reconnect.ReconnectPolicy;
import io.github.xxd763795151.fsconsole.config.FsConsoleProperties;
import io.github.xxd763795151.fsconsole.system.setting.Setting;
import io.github.xxd763795151.fsconsole.system.setting.SettingsService;
import org.springframework.stereotype.Component;

import java.time.Duration;

/**
 * 统一创建 InboundClient。所有客户端共享一个 EslResources（虚拟线程 worker），不为每个节点单独建线程池。
 */
@Component
public class EslClientFactory {

    /** 节点可能需要的事件：心跳（运行状态补充）与网关状态变化（网关缓存失效）。 */
    static final String[] SYSTEM_EVENTS = {"HEARTBEAT", "CUSTOM", "sofia::gateway_state"};

    private final EslResources resources;
    private final FsConsoleProperties properties;
    private final SettingsService settings;

    public EslClientFactory(EslResources resources, FsConsoleProperties properties, SettingsService settings) {
        this.resources = resources;
        this.properties = properties;
        this.settings = settings;
    }

    private ReconnectPolicy reconnectPolicy() {
        return ReconnectPolicy.exponential()
                .initialDelay(properties.esl().reconnectInitialDelay())
                .maxDelay(Duration.ofSeconds(settings.intValue(Setting.ESL_RECONNECT_MAX_DELAY_SEC)))
                .multiplier(2.0)
                .jitter(0.2)
                .build();
    }

    private InboundClient.Builder base(NodeEndpoint endpoint, String purpose) {
        return InboundClient.builder()
                .name("fs-" + endpoint.nodeId() + "-" + purpose)
                .address(endpoint.host(), endpoint.port())
                .password(endpoint.password())
                .connectTimeout(endpoint.connectTimeout())
                .commandTimeout(endpoint.commandTimeout())
                .jobTimeout(properties.esl().jobTimeout())
                .closeTimeout(Duration.ofSeconds(3))
                .disconnectedCommandPolicy(DisconnectedCommandPolicy.FAIL_FAST)
                .resources(resources);
    }

    /** 命令连接：只执行 api/bgapi，订阅 BACKGROUND_JOB 用于跟踪后台命令结果。 */
    public InboundClient commandClient(NodeEndpoint endpoint) {
        return base(endpoint, "cmd")
                .events("BACKGROUND_JOB")
                .maxQueuedCommands(500)
                .reconnectPolicy(reconnectPolicy())
                .retryInitialConnect(true)
                .build();
    }

    /** 事件连接：仅订阅必要事件，积压超过上限时丢弃，避免慢消费阻塞 socket。 */
    public InboundClient eventClient(NodeEndpoint endpoint, EslMetrics metrics) {
        int high = settings.intValue(Setting.ESL_EVENT_QUEUE_CAPACITY);
        return base(endpoint, "evt")
                .events(SYSTEM_EVENTS)
                .dispatch(new DispatchOptions(DispatchMode.SEQUENTIAL, 1, high, high / 2, BackpressureStrategy.DROP))
                .metrics(metrics)
                .reconnectPolicy(reconnectPolicy())
                .retryInitialConnect(true)
                .build();
    }

    /** 日志连接：按需创建，超出处理能力的日志直接丢弃。 */
    public InboundClient logClient(NodeEndpoint endpoint, LogLevel level, EslMetrics metrics) {
        return base(endpoint, "log")
                .logLevel(level)
                .dispatch(new DispatchOptions(DispatchMode.SEQUENTIAL, 1, 5000, 2500, BackpressureStrategy.DROP))
                .metrics(metrics)
                .reconnectPolicy(reconnectPolicy())
                .retryInitialConnect(true)
                .build();
    }

    /** 终端测试跟踪所需的 Channel 事件。 */
    static final String[] CHANNEL_EVENTS = {"CHANNEL_PROGRESS", "CHANNEL_PROGRESS_MEDIA", "CHANNEL_ANSWER",
            "CHANNEL_BRIDGE", "CHANNEL_EXECUTE_COMPLETE", "PLAYBACK_START", "PLAYBACK_STOP", "CHANNEL_HANGUP_COMPLETE"};

    /**
     * Channel 事件连接：带哨兵过滤建立，只接收之后按 Unique-ID 显式登记的 Channel 事件。
     * 同一 Channel 的事件按顺序分发。
     */
    public InboundClient channelEventClient(NodeEndpoint endpoint, EslMetrics metrics) {
        return base(endpoint, "chan")
                .events(CHANNEL_EVENTS)
                .filter(ChannelEventConnection.FILTER_HEADER, ChannelEventConnection.SENTINEL_UUID)
                .dispatch(new DispatchOptions(DispatchMode.PER_CHANNEL_ORDERED, 4, 5000, 2500, BackpressureStrategy.DROP))
                .metrics(metrics)
                .reconnectPolicy(reconnectPolicy())
                .retryInitialConnect(true)
                .build();
    }

    /** 连接测试：不重连。 */
    public InboundClient probeClient(NodeEndpoint endpoint) {
        return base(endpoint, "probe")
                .reconnectPolicy(ReconnectPolicy.none())
                .retryInitialConnect(false)
                .build();
    }
}
