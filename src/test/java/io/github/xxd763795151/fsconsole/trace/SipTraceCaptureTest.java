package io.github.xxd763795151.fsconsole.trace;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class SipTraceCaptureTest {

    private static final String SEP = "   ------------------------------------------------------------------------\n";

    private final List<SipMessage> received = new ArrayList<>();
    private final List<String> losses = new ArrayList<>();

    private SipTraceCapture capture(int buffer, int perSecond) {
        return new SipTraceCapture(1, null, new SipTraceCapture.Settings(() -> buffer, () -> 8000, () -> perSecond,
                () -> false), new SipTraceCapture.Listener() {
            @Override
            public void onMessage(long nodeId, SipMessage message) {
                received.add(message);
            }

            @Override
            public void onLoss(long nodeId, String reason, int dropped) {
                losses.add(reason);
            }
        });
    }

    private static String message(String dir, String firstLine, String via, String callId) {
        String header = "send".equals(dir) ? "send 100 bytes to udp/[192.168.1.20]:5060 at 01:00:00.0:\n"
                : "recv 100 bytes from udp/[192.168.1.20]:5060 at 01:00:00.0:\n";
        return header + SEP + "   " + firstLine + "\n   Via: SIP/2.0/UDP " + via + ";branch=z9hG4bK\n   Call-ID: " + callId
                + "\n   CSeq: 1 INVITE\n   \n" + SEP;
    }

    @Test
    void infersProfileFromLocalEndpointThenCallId() {
        SipTraceCapture c = capture(100, 1000);
        c.context(Map.of("192.168.1.5:5060", "internal", "192.168.1.5:5080", "external"), Set.of("internal", "external"));
        // 收到的请求：请求 URI 指向 internal 的本端地址
        c.accept(message("recv", "INVITE sip:1000@192.168.1.5 SIP/2.0", "192.168.1.20:5060", "call-a"));
        // 发出的响应只含对端 Via：按同一 Call-ID 继承
        c.accept(message("send", "SIP/2.0 200 OK", "192.168.1.20:5060", "call-a"));
        // 发出的请求：最上面的 Via 是 external 的本端地址
        c.accept(message("send", "INVITE sip:9000@10.0.0.1 SIP/2.0", "192.168.1.5:5080", "call-b"));
        // 无法推断
        c.accept(message("recv", "OPTIONS sip:10.0.0.7 SIP/2.0", "10.0.0.1:5060", "call-c"));

        assertThat(received).extracting(SipMessage::profile).containsExactly("internal", "internal", "external", null);
        assertThat(received).extracting(SipMessage::profileSource).containsExactly("ENDPOINT", "CALL_ID", "ENDPOINT", null);
        assertThat(received).extracting(SipMessage::seq).containsExactly(1L, 2L, 3L, 4L);
        assertThat(c.messages(2, m -> true, 10)).extracting(SipMessage::seq).containsExactly(3L, 4L);
    }

    @Test
    void singleTracedProfileIsUsedAsFallback() {
        SipTraceCapture c = capture(100, 1000);
        c.context(Map.of(), Set.of("internal"));
        c.accept(message("recv", "OPTIONS sip:example.com SIP/2.0", "10.0.0.1:5060", "x"));
        assertThat(received.getFirst().profile()).isEqualTo("internal");
        assertThat(received.getFirst().profileSource()).isEqualTo("ONLY_TRACED");
    }

    @Test
    void capturesUnindentedConsoleSampleAndMasksItsAuthorization() throws IOException {
        SipTraceCapture c = capture(100, 1000);
        c.context(Map.of("192.0.2.10:5060", "internal"), Set.of("internal"));
        try (var input = getClass().getResourceAsStream("/trace/siptrace-console-register.txt")) {
            c.accept(new String(input.readAllBytes(), StandardCharsets.UTF_8));
        }
        assertThat(received).hasSize(2).allMatch(m -> !m.incomplete() && !m.truncated());
        assertThat(received).extracting(SipMessage::method).containsExactly("REGISTER", "REGISTER");
        assertThat(received).extracting(SipMessage::callId).containsOnly("console-register-sample");
        assertThat(received).extracting(SipMessage::profile).containsOnly("internal");
        assertThat(received.getLast().statusCode()).isEqualTo(200);
        assertThat(received.getFirst().text()).contains("Authorization: Digest ******").doesNotContain("sample-digest-response");
        assertThat(losses).isEmpty();
    }

    @Test
    void bufferEvictsOldestAndRateLimitDrops() {
        SipTraceCapture c = capture(3, 1000);
        for (int i = 0; i < 5; i++) {
            c.accept(message("recv", "OPTIONS sip:x SIP/2.0", "10.0.0.1:5060", "c" + i));
        }
        assertThat(c.size()).isEqualTo(3);
        assertThat(c.evicted()).isEqualTo(2);
        assertThat(c.oldestSeq()).isEqualTo(3);

        SipTraceCapture limited = capture(100, 2);
        for (int i = 0; i < 10; i++) {
            limited.accept(message("recv", "OPTIONS sip:x SIP/2.0", "10.0.0.1:5060", "d" + i));
        }
        assertThat(limited.size()).isLessThan(10);
        assertThat(limited.dropped()).isGreaterThan(0);
        assertThat(losses).anyMatch(r -> r.contains("速率上限"));
    }
}
