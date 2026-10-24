package io.github.xxd763795151.fsconsole.collector;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * 网关状态判定。NOREG 表示配置为不注册，属于正常状态，不能直接判定为故障。
 */
public final class GatewayHealth {

    private static final Set<String> ABNORMAL_STATES = Set.of("FAILED", "FAIL_WAIT", "EXPIRED", "TIMEOUT");

    private GatewayHealth() {
    }

    public static boolean abnormal(Map<String, String> gateway) {
        String status = gateway.getOrDefault("status", "").toUpperCase(Locale.ROOT);
        String state = gateway.getOrDefault("state", "").toUpperCase(Locale.ROOT);
        return "DOWN".equals(status) || ABNORMAL_STATES.contains(state);
    }
}
