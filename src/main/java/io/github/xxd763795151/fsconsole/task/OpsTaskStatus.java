package io.github.xxd763795151.fsconsole.task;

/** 任务整体状态。 */
public enum OpsTaskStatus {
    PENDING, RUNNING, SUCCESS, PARTIAL, FAILED, TIMEOUT, CANCELLED;

    public boolean finished() {
        return this != PENDING && this != RUNNING;
    }
}
