package io.github.xxd763795151.fsconsole.esl;

import java.time.Duration;

/**
 * 建立 ESL 连接所需的参数（含明文密码，仅在 ESL 层内部使用，不得输出到日志或接口）。
 */
public record NodeEndpoint(long nodeId, String name, String host, int port, String password,
                           Duration connectTimeout, Duration commandTimeout) {

    @Override
    public String toString() {
        return "NodeEndpoint{nodeId=" + nodeId + ", name=" + name + ", address=" + host + ":" + port + "}";
    }
}
