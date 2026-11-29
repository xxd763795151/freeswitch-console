package io.github.xxd763795151.fsconsole.diagnose;

import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.esl.CommandRequest;
import io.github.xxd763795151.fsconsole.esl.CommandResult;
import io.github.xxd763795151.fsconsole.esl.EslCommandGateway;
import org.springframework.http.HttpStatus;

import java.time.Duration;
import java.time.Instant;

/**
 * 单次诊断的执行预算：限制命令数量、总时长与累计返回字符数，避免诊断无限执行或返回过大数据。
 * 非线程安全，单次诊断内顺序使用。
 */
public final class DiagnoseBudget {

    private final EslCommandGateway gateway;
    private final long nodeId;
    private final int maxCommands;
    private final Instant deadline;
    private final int maxChars;
    private int used;
    private long chars;
    private boolean truncated;

    public DiagnoseBudget(EslCommandGateway gateway, long nodeId, int maxCommands, Duration maxDuration, int maxChars) {
        this.gateway = gateway;
        this.nodeId = nodeId;
        this.maxCommands = maxCommands;
        this.deadline = Instant.now().plus(maxDuration);
        this.maxChars = maxChars;
    }

    /** 预算耗尽时抛出 {@link Exhausted}，调用方将相应检查项标记为“未完成”。 */
    public CommandResult run(String command, boolean heavy) {
        if (used >= maxCommands) {
            throw new Exhausted("已达到单次诊断命令数上限（" + maxCommands + "）");
        }
        Duration remaining = Duration.between(Instant.now(), deadline);
        if (remaining.isNegative() || remaining.isZero()) {
            throw new Exhausted("已达到单次诊断最长执行时间");
        }
        if (chars >= maxChars) {
            throw new Exhausted("已达到单次诊断返回数据上限");
        }
        used++;
        CommandRequest.Builder b = CommandRequest.api(nodeId, command).timeout(remaining);
        if (heavy) {
            b.heavy();
        }
        CommandResult r = gateway.executeSync(b.build());
        chars += r.body() == null ? 0 : r.body().length();
        if (r.truncated() || chars > maxChars) {
            truncated = true;
        }
        return r;
    }

    public int used() {
        return used;
    }

    public boolean truncated() {
        return truncated;
    }

    /** 预算耗尽。 */
    public static final class Exhausted extends BizException {
        public Exhausted(String message) {
            super(HttpStatus.TOO_MANY_REQUESTS, message);
        }
    }
}
