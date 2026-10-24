package io.github.xxd763795151.fsconsole.esl;

import java.time.Duration;
import java.util.Objects;

/**
 * 提交给调度中心的一条 ESL 命令。
 *
 * @param heavy        B 类较重查询（完整 Channel 列表、注册列表等），占用单独的并发配额
 * @param timeout      本地等待超时；null 使用节点命令超时
 * @param cacheKey     非空时启用缓存与在途请求合并
 * @param cacheTtl     缓存时长；为 0 时仅合并在途请求
 * @param forceRefresh 跳过缓存读取（结果仍写入缓存）
 */
public record CommandRequest(long nodeId, String command, Mode mode, CommandPriority priority, boolean heavy,
                             Duration timeout, String cacheKey, Duration cacheTtl, boolean forceRefresh) {

    public enum Mode { API, BGAPI }

    public CommandRequest {
        Objects.requireNonNull(command, "command");
        Objects.requireNonNull(mode, "mode");
        Objects.requireNonNull(priority, "priority");
    }

    public static Builder api(long nodeId, String command) {
        return new Builder(nodeId, command, Mode.API);
    }

    public static Builder bgapi(long nodeId, String command) {
        return new Builder(nodeId, command, Mode.BGAPI);
    }

    public static final class Builder {
        private final long nodeId;
        private final String command;
        private final Mode mode;
        private CommandPriority priority = CommandPriority.INTERACTIVE;
        private boolean heavy;
        private Duration timeout;
        private String cacheKey;
        private Duration cacheTtl = Duration.ZERO;
        private boolean forceRefresh;

        private Builder(long nodeId, String command, Mode mode) {
            this.nodeId = nodeId;
            this.command = command;
            this.mode = mode;
        }

        public Builder heavy() {
            this.heavy = true;
            return this;
        }

        /** 后台采集任务，优先级低于用户交互请求。 */
        public Builder collect() {
            this.priority = CommandPriority.COLLECT;
            return this;
        }

        public Builder timeout(Duration timeout) {
            this.timeout = timeout;
            return this;
        }

        /** 以命令本身作为缓存键。 */
        public Builder cache(Duration ttl) {
            return cache(command, ttl);
        }

        public Builder cache(String key, Duration ttl) {
            this.cacheKey = key;
            this.cacheTtl = ttl == null ? Duration.ZERO : ttl;
            return this;
        }

        public Builder refresh(boolean forceRefresh) {
            this.forceRefresh = forceRefresh;
            return this;
        }

        public CommandRequest build() {
            return new CommandRequest(nodeId, command, mode, priority, heavy, timeout, cacheKey, cacheTtl, forceRefresh);
        }
    }
}
