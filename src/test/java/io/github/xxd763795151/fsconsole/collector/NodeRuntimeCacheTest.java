package io.github.xxd763795151.fsconsole.collector;

import io.github.xxd763795151.esl.event.EslEvent;
import io.github.xxd763795151.esl.event.EventFormat;
import io.github.xxd763795151.esl.protocol.EslHeaders;
import io.github.xxd763795151.fsconsole.esl.EslCommandGateway;
import io.github.xxd763795151.fsconsole.esl.NodeConnectionManager;
import org.junit.jupiter.api.Test;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;

class NodeRuntimeCacheTest {

    @Test
    void gatewayStateUsesPingStatusAndKeepsEventHistory() {
        NodeRuntimeCache cache = new NodeRuntimeCache(mock(NodeConnectionManager.class), mock(EslCommandGateway.class));
        cache.updateGateways(1L, List.of(Map.of("name", "gw1", "profile", "external", "state", "REGED", "status", "UP")));

        Map<String, String> headers = new LinkedHashMap<>();
        headers.put("Event-Name", "CUSTOM");
        headers.put("Event-Subclass", "sofia::gateway_state");
        headers.put("Gateway", "gw1");
        headers.put("State", "FAIL_WAIT");
        headers.put("Ping-Status", "DOWN");
        headers.put("Status", "403");
        headers.put("Phrase", "Forbidden");
        cache.onNodeEvent(1L, new EslEvent(EslHeaders.of(headers), null, EventFormat.PLAIN));

        Map<String, String> gw = cache.gateways(1L).getFirst();
        assertThat(gw.get("state")).isEqualTo("FAIL_WAIT");
        assertThat(gw.get("status")).isEqualTo("DOWN");
        List<GatewayStateEvent> events = cache.gatewayEvents(1L, "gw1");
        assertThat(events).hasSize(1);
        assertThat(events.getFirst().status()).isEqualTo("403");
        assertThat(events.getFirst().phrase()).isEqualTo("Forbidden");
        assertThat(cache.gatewayEvents(1L, "other")).isEmpty();
    }
}
