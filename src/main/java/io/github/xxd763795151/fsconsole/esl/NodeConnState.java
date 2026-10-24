package io.github.xxd763795151.fsconsole.esl;

/**
 * 节点 ESL 命令连接状态（平台视角）。
 */
public enum NodeConnState {
    /** 节点已禁用，不建立连接。 */
    DISABLED,
    /** 首次连接中。 */
    CONNECTING,
    /** 已认证，可执行命令。 */
    ONLINE,
    /** 连接断开，按退避策略自动重连中。 */
    RECONNECTING,
    /** 手动断开或重连策略放弃，不再自动重连。 */
    OFFLINE,
    /** ESL 认证失败或被 ACL 拒绝，不自动重试，需修正配置后手动重连。 */
    AUTH_FAILED;

    public boolean isOnline() {
        return this == ONLINE;
    }
}
