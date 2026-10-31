package io.github.xxd763795151.fsconsole.trace;

import io.github.xxd763795151.esl.command.LogLevel;
import io.github.xxd763795151.esl.event.LogLine;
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

    private static LogLine log(String channel, String func, String text) {
        return new LogLine(LogLevel.DEBUG, channel, "sofia.c", func, 0, "", text);
    }

    /** 真实节点：无缩进、无尾分隔行的 200 OK（带 SDP）之后，会话日志打印 sofia 重新序列化的 Remote SDP。 */
    private static List<LogLine> answerWithRemoteSdpLog(String traceChannel, String sessionChannel) {
        List<String> sdp = List.of("v=0", "o=- 4001 4002 IN IP4 198.51.100.20", "s=pjmedia", "t=0 0",
                "m=audio 15320 RTP/AVP 8 101", "c=IN IP4 198.51.100.20", "a=rtcp:4001 IN IP4 10.8.1.3", "a=sendrecv",
                "a=rtpmap:8 PCMA/8000", "a=rtpmap:101 telephone-event/8000", "a=fmtp:101 0-16");
        int length = (String.join("\r\n", sdp) + "\r\n").getBytes(StandardCharsets.UTF_8).length;
        String ok = "recv 640 bytes from udp/[198.51.100.20]:14900 at 13:15:03.257712:\n" + SEP.stripLeading()
                + "SIP/2.0 200 OK\nVia: SIP/2.0/UDP 192.0.2.10;branch=z9hG4bK-sdp;rport=5060\nCall-ID: remote-sdp\n"
                + "From: <sip:1012@192.0.2.10>;tag=a\nTo: <sip:1000@192.0.2.10>;tag=b\nCSeq: 2 INVITE\n"
                + "Content-Type: application/sdp\nContent-Length: " + length + "\n\n" + String.join("\n", sdp) + "\n\n";
        // 多行日志只有首行带前缀；sofia 重新输出的 SDP 省略 a=sendrecv、a=rtcp 移到末尾
        String state = "2026-10-31 13:14:58.544263 [DEBUG] sofia.c:7542 Channel sofia/internal/1000@198.51.100.20"
                + " entering state [ready][200]\n";
        String remoteSdp = "2026-10-31 13:14:58.544263 [DEBUG] sofia.c:7552 Remote SDP:\nv=0\r\n"
                + "o=- 4001 4002 IN IP4 198.51.100.20\r\ns=pjmedia\r\nt=0 0\r\nm=audio 15320 RTP/AVP 8 101\r\n"
                + "c=IN IP4 198.51.100.20\r\na=rtpmap:8 PCMA/8000\r\na=rtpmap:101 telephone-event/8000\r\n"
                + "a=fmtp:101 0-16\r\na=rtcp:4001 IN IP4 10.8.1.3\r\n\n";
        String ack = "send 300 bytes to udp/[198.51.100.20]:14900 at 13:15:03.258001:\n" + SEP.stripLeading()
                + "ACK sip:1000@198.51.100.20:14900 SIP/2.0\nVia: SIP/2.0/UDP 192.0.2.10;branch=z9hG4bK-ack\n"
                + "Call-ID: remote-sdp\nCSeq: 2 ACK\nContent-Length: 0\n\n";
        return List.of(log(traceChannel, "logger", ok), log(sessionChannel, "sofia_handle_sip_i_state", state),
                log(sessionChannel, "sofia_handle_sip_i_state", remoteSdp), log(traceChannel, "logger", ack));
    }

    @Test
    void ignoresMultiLineSessionLogBetweenTraceOutput() {
        SipTraceCapture c = capture(100, 1000);
        answerWithRemoteSdpLog("1", "3").forEach(c::onLine);
        assertThat(received).extracting(SipMessage::method).containsExactly("INVITE", "ACK");
        assertThat(received).allMatch(m -> !m.incomplete() && !m.truncated());
        assertThat(received.getFirst().statusCode()).isEqualTo(200);
        assertThat(received.getFirst().text()).containsOnlyOnce("v=0").contains("a=sendrecv")
                .endsWith("a=fmtp:101 0-16\n");
    }

    @Test
    void onlyLogCleanOrUnknownChannelIsTraceSource() {
        assertThat(SipTraceCapture.traceChannel("1")).isTrue();
        assertThat(SipTraceCapture.traceChannel(" 1 ")).isTrue();
        assertThat(SipTraceCapture.traceChannel(null)).isTrue();
        assertThat(SipTraceCapture.traceChannel("")).isTrue();
        assertThat(SipTraceCapture.traceChannel("0")).isFalse();
        assertThat(SipTraceCapture.traceChannel("3")).isFalse();
    }

    @Test
    void fallsBackToLineFilterWithoutTextChannel() {
        SipTraceCapture c = capture(100, 1000);
        answerWithRemoteSdpLog(null, null).forEach(c::onLine);
        // 无法区分来源时，会话日志的续行被当成正文，长度不符只能标记不完整，不会被当成完整报文
        assertThat(received).extracting(SipMessage::method).containsExactly("INVITE", "ACK");
        assertThat(received.getFirst().incomplete()).isTrue();
        assertThat(received.getLast().incomplete()).isFalse();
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
