package io.github.xxd763795151.fsconsole.task;

/**
 * 单节点执行状态。CANCELLED 仅表示未下发即被取消；已下发（RUNNING）的命令不能撤回。
 * TIMEOUT 表示本地停止等待，远端可能仍在执行；UNKNOWN 表示平台重启等原因导致结果无法确认。
 */
public enum OpsItemStatus {
    PENDING, RUNNING, SUCCESS, FAILED, TIMEOUT, CANCELLED, UNKNOWN;

    public boolean finished() {
        return this != PENDING && this != RUNNING;
    }
}
