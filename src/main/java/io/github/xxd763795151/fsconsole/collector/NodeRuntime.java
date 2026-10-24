package io.github.xxd763795151.fsconsole.collector;

import io.github.xxd763795151.fsconsole.esl.parser.SofiaParser.ProfileSummary;
import io.github.xxd763795151.fsconsole.esl.parser.StatusInfo;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;

/**
 * 单节点运行态数据（内存，不持久化）。由采集任务与系统事件更新，供页面直接读取。
 */
public final class NodeRuntime {

    final long nodeId;

    volatile StatusInfo status;
    volatile Instant statusAt;
    volatile Integer channels;
    volatile Integer calls;
    volatile Instant countsAt;
    volatile List<ProfileSummary> profiles;
    volatile Instant profilesAt;
    volatile List<Map<String, String>> gateways;
    volatile Instant gatewaysAt;
    volatile String version;
    volatile Set<String> modules;
    volatile Boolean sofiaAvailable;
    volatile Instant capabilitiesAt;
    /** 事件队列积压丢弃过事件，部分数据可能不完整，下次全量采集后清除。 */
    volatile boolean dataIncomplete;
    final Map<String, CollectState> collect = new ConcurrentHashMap<>();

    NodeRuntime(long nodeId) {
        this.nodeId = nodeId;
    }

    /** 清空连接相关的运行态（断线重连后重新采集）。保留最后已知版本号用于展示。 */
    void reset() {
        status = null;
        statusAt = null;
        channels = null;
        calls = null;
        countsAt = null;
        profiles = null;
        profilesAt = null;
        gateways = null;
        gatewaysAt = null;
        modules = null;
        sofiaAvailable = null;
        capabilitiesAt = null;
        dataIncomplete = false;
    }

    public static final class CollectState {
        volatile int consecutiveFailures;
        volatile String lastError;
        volatile Instant lastErrorAt;
        volatile Instant lastSuccessAt;
        volatile long lastDurationMs;

        public int consecutiveFailures() {
            return consecutiveFailures;
        }

        public String lastError() {
            return lastError;
        }

        public Instant lastErrorAt() {
            return lastErrorAt;
        }

        public Instant lastSuccessAt() {
            return lastSuccessAt;
        }

        public long lastDurationMs() {
            return lastDurationMs;
        }
    }
}
