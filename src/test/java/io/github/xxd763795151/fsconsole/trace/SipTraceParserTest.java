package io.github.xxd763795151.fsconsole.trace;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

class SipTraceParserTest {

    private static final String SEP = "   ------------------------------------------------------------------------\n";

    private static List<SipTraceParser.Block> feed(SipTraceParser p, String... texts) {
        List<SipTraceParser.Block> out = new ArrayList<>();
        for (String t : texts) {
            out.addAll(p.accept(t, Instant.now()));
        }
        return out;
    }

    /** 与 sofia-sip tport_log_msg 一致：行内容与换行分开输出，每行一个日志事件。 */
    private static String[] perLine(String header, String... lines) {
        List<String> events = new ArrayList<>();
        events.add(header);
        events.add(SEP);
        for (String l : lines) {
            events.add("   " + l);
            events.add("\n");
        }
        events.add(SEP);
        return events.toArray(String[]::new);
    }

    @Test
    void parsesFragmentedPerLineOutput() {
        SipTraceParser p = new SipTraceParser(8000);
        List<SipTraceParser.Block> blocks = feed(p, perLine("recv 512 bytes from udp/[192.168.1.20]:5060 at 12:13:14.151627:\n",
                "INVITE sip:1000@192.168.1.5:5060 SIP/2.0",
                "Via: SIP/2.0/UDP 192.168.1.20:5060;branch=z9hG4bK-1",
                "Call-ID: abc@192.168.1.20",
                "CSeq: 1 INVITE",
                "",
                "v=0"));
        assertThat(blocks).hasSize(1);
        SipTraceParser.Block b = blocks.getFirst();
        assertThat(b.send()).isFalse();
        assertThat(b.transport()).isEqualTo("udp");
        assertThat(b.remoteAddress()).isEqualTo("192.168.1.20");
        assertThat(b.remotePort()).isEqualTo(5060);
        assertThat(b.bytes()).isEqualTo(512);
        assertThat(b.logTime()).isEqualTo("12:13:14.151627");
        assertThat(b.lines()).containsExactly("INVITE sip:1000@192.168.1.5:5060 SIP/2.0",
                "Via: SIP/2.0/UDP 192.168.1.20:5060;branch=z9hG4bK-1", "Call-ID: abc@192.168.1.20", "CSeq: 1 INVITE", "", "v=0");
        assertThat(b.incomplete()).isFalse();
    }

    @Test
    void parsesWholeBlockAndIgnoresUnrelatedLogLines() {
        SipTraceParser p = new SipTraceParser(8000);
        String block = "send 380 bytes to tls/[2001:db8::1]:5061 at 08:57:13.524553:\n" + SEP
                + "   SIP/2.0 200 OK\n   i: x1\n   CSeq: 2 REGISTER\n   \n" + SEP;
        List<SipTraceParser.Block> blocks = feed(p, "New Channel sofia/internal/1000@x [abc]\n", block,
                "Hangup sofia/internal/1000@x [CS_EXECUTE]\n");
        assertThat(blocks).hasSize(1);
        assertThat(blocks.getFirst().send()).isTrue();
        assertThat(blocks.getFirst().transport()).isEqualTo("tls");
        assertThat(blocks.getFirst().remoteAddress()).isEqualTo("2001:db8::1");
        assertThat(blocks.getFirst().remotePort()).isEqualTo(5061);
        assertThat(blocks.getFirst().lines()).containsExactly("SIP/2.0 200 OK", "i: x1", "CSeq: 2 REGISTER", "");
    }

    @Test
    void newHeaderInterruptsUnfinishedMessage() {
        SipTraceParser p = new SipTraceParser(8000);
        List<SipTraceParser.Block> blocks = feed(p,
                "recv 100 bytes from wss/[10.0.0.9]:7443 at 01:02:03.000001:\n", SEP, "   OPTIONS sip:a SIP/2.0", "\n",
                // 其他 Profile 的消息交错输出
                "send 90 bytes to tcp/[10.0.0.8]:5080 at 01:02:03.000002:\n", SEP, "   SIP/2.0 200 OK\n", SEP);
        assertThat(blocks).hasSize(2);
        assertThat(blocks.get(0).incomplete()).isTrue();
        assertThat(blocks.get(0).transport()).isEqualTo("wss");
        assertThat(blocks.get(1).incomplete()).isFalse();
        assertThat(blocks.get(1).transport()).isEqualTo("tcp");
    }

    @Test
    void interleavedForeignLinesAreSkippedAndStaleMessagesFlushed() {
        SipTraceParser p = new SipTraceParser(8000);
        assertThat(feed(p, "recv 10 bytes from udp/[1.2.3.4]:5060 at 01:02:03.4:\n", SEP, "   BYE sip:x SIP/2.0\n",
                "switch_core_session.c: some debug line\n")).isEmpty();
        List<SipTraceParser.Block> stale = p.flushStale(Instant.now().plusSeconds(5));
        assertThat(stale).hasSize(1);
        assertThat(stale.getFirst().incomplete()).isTrue();
        assertThat(stale.getFirst().lines()).containsExactly("BYE sip:x SIP/2.0");
    }

    @Test
    void longMessagesAreTruncated() {
        SipTraceParser p = new SipTraceParser(40);
        List<SipTraceParser.Block> blocks = feed(p, perLine("recv 10 bytes from udp/[1.2.3.4]:5060 at 01:02:03.4:\n",
                "MESSAGE sip:x SIP/2.0", "X-Long: " + "a".repeat(100), "Call-ID: c"));
        assertThat(blocks.getFirst().truncated()).isTrue();
        assertThat(String.join("\n", blocks.getFirst().lines()).length()).isLessThanOrEqualTo(40);
    }

    @Test
    void extractsFieldsWithCompactHeadersAndMasksCredentials() {
        SipTraceParser p = new SipTraceParser(8000);
        SipTraceParser.Block b = feed(p, perLine("recv 600 bytes from udp/[192.168.1.20]:5060 at 12:00:00.1:\n",
                "REGISTER sip:192.168.1.5 SIP/2.0",
                "v: SIP/2.0/UDP 192.168.1.20:5060;branch=z9hG4bK-9",
                "v: SIP/2.0/UDP 10.9.9.9:5060;branch=z9hG4bK-8",
                "f: <sip:1000@192.168.1.5>;tag=a",
                "t: <sip:1000@192.168.1.5>",
                "i: reg-call-1",
                "CSeq: 7 REGISTER",
                "m: <sip:1000@192.168.1.20:5060>",
                "Authorization: Digest username=\"1000\", realm=\"r\", nonce=\"n\", response=\"0123456789abcdef\"",
                "User-Agent: Sim Phone",
                "",
                "a=crypto:1 AES_CM_128_HMAC_SHA1_80 inline:WVNfX19zZW1jdGwgKCkgewkyMjA7fQp9CnVubGVz|2^20|1:32")).getFirst();
        SipMessage.Parsed m = SipMessage.parse(b, false);
        assertThat(m.request()).isTrue();
        assertThat(m.method()).isEqualTo("REGISTER");
        assertThat(m.requestUri()).isEqualTo("sip:192.168.1.5");
        assertThat(m.callId()).isEqualTo("reg-call-1");
        assertThat(m.cseq()).isEqualTo("7 REGISTER");
        assertThat(m.via()).contains("192.168.1.20:5060").doesNotContain("10.9.9.9");
        assertThat(m.from()).contains("tag=a");
        assertThat(m.contact()).isEqualTo("<sip:1000@192.168.1.20:5060>");
        assertThat(m.userAgent()).isEqualTo("Sim Phone");
        assertThat(m.text()).doesNotContain("0123456789abcdef").doesNotContain("WVNfX19zZW1jdGw")
                .contains("Authorization: Digest ******").contains("inline:******");
        // 请求 URI 缺省端口按 5060 补全
        assertThat(m.endpoints()).contains("192.168.1.5:5060", "192.168.1.20:5060");

        SipTraceParser.Block resp = feed(p, perLine("send 300 bytes to udp/[192.168.1.20]:5060 at 12:00:00.2:\n",
                "SIP/2.0 401 Unauthorized", "Call-ID: reg-call-1", "CSeq: 7 REGISTER")).getFirst();
        SipMessage.Parsed r = SipMessage.parse(resp, false);
        assertThat(r.request()).isFalse();
        assertThat(r.statusCode()).isEqualTo(401);
        assertThat(r.reason()).isEqualTo("Unauthorized");
        assertThat(r.method()).isEqualTo("REGISTER");
        assertThat(r.toMessage(1, null, null).summary()).isEqualTo("401 Unauthorized (REGISTER)");
    }

    @ParameterizedTest
    @ValueSource(ints = {1, 17, 8192})
    void parsesConsoleRegisterSampleWithoutIndentOrClosingSeparator(int chunkSize) throws IOException {
        String text;
        try (var input = getClass().getResourceAsStream("/trace/siptrace-console-register.txt")) {
            text = new String(input.readAllBytes(), StandardCharsets.UTF_8);
        }
        SipTraceParser p = new SipTraceParser(8000);
        List<SipTraceParser.Block> blocks = new ArrayList<>();
        for (int i = 0; i < text.length(); i += chunkSize) {
            blocks.addAll(p.accept(text.substring(i, Math.min(text.length(), i + chunkSize)), Instant.now()));
        }
        assertThat(blocks).hasSize(2).allMatch(b -> !b.incomplete() && !b.truncated());
        assertThat(blocks).extracting(SipTraceParser.Block::send).containsExactly(false, true);
        SipMessage.Parsed request = SipMessage.parse(blocks.getFirst(), false);
        SipMessage.Parsed response = SipMessage.parse(blocks.getLast(), false);
        assertThat(request.method()).isEqualTo("REGISTER");
        assertThat(request.callId()).isEqualTo("console-register-sample");
        assertThat(request.cseq()).isEqualTo("168 REGISTER");
        assertThat(request.text()).contains("Authorization: Digest ******").doesNotContain("sample-digest-response");
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.method()).isEqualTo("REGISTER");
        assertThat(response.callId()).isEqualTo(request.callId());
        assertThat(p.flushStale(Instant.now().plusSeconds(5))).isEmpty();
    }

    @Test
    void unindentedHeadersIgnoreOrdinaryLogsAndSupportCompactLength() {
        SipTraceParser p = new SipTraceParser(8000);
        List<SipTraceParser.Block> blocks = feed(p,
                "recv 300 bytes from udp/[192.0.2.20]:5060 at 12:00:00.1:\n" + SEP,
                "2026-10-26 21:39:55.000000 [DEBUG] sofia.c:7493 Channel entering state [ready]\n",
                "REGISTER sip:192.0.2.10 SIP/2.0\n",
                "Call-ID: unindented\nsofia.c:7493 Channel entering state [ready]\n",
                "[DEBUG] switch_core_media.c:5524 Audio Codec Compare\n",
                "CSeq: 1 REGISTER\nl: 0\n\n");
        assertThat(blocks).hasSize(1);
        assertThat(blocks.getFirst().incomplete()).isFalse();
        assertThat(SipMessage.parse(blocks.getFirst(), false).text()).doesNotContain("Channel", "Codec");
        assertThat(SipMessage.parse(blocks.getFirst(), false).callId()).isEqualTo("unindented");
    }

    @Test
    void validatesUtf8BodyLengthWithNormalizedLineEndingsAndNoClosingSeparator() {
        for (String body : List.of("你好", "v=0\r\ns=你好\r\n", "v=0\ns=你好\n", "v=0\r\ns=你好")) {
            SipTraceParser p = new SipTraceParser(8000);
            String loggedBody = body.replace("\r\n", "\n");
            if (!loggedBody.endsWith("\n")) {
                loggedBody += "\n";
            }
            assertThat(feed(p, bodyMessage(body.getBytes(StandardCharsets.UTF_8).length, loggedBody))).isEmpty();
            List<SipTraceParser.Block> blocks = p.flushStale(Instant.now().plusSeconds(5));
            assertThat(blocks).hasSize(1);
            assertThat(blocks.getFirst().incomplete()).as(body).isFalse();
            assertThat(SipMessage.parse(blocks.getFirst(), false).text()).contains("你好");
        }
    }

    @Test
    void waitsForBoundaryInsteadOfMistakingIntermediateBodyLineForCompletion() {
        SipTraceParser p = new SipTraceParser(8000);
        // 第一行 a 加 CRLF 恰好也是 3 字节，但完整正文实际是 a\nb。
        assertThat(feed(p, bodyMessage(3, "a\n"))).isEmpty();
        assertThat(feed(p, "b\n")).isEmpty();
        List<SipTraceParser.Block> blocks = feed(p,
                "send 100 bytes to udp/[192.0.2.20]:5060 at 12:00:00.2:\n");
        assertThat(blocks).hasSize(1);
        assertThat(blocks.getFirst().incomplete()).isFalse();
        assertThat(blocks.getFirst().lines()).containsSubsequence("a", "b");
    }

    @ParameterizedTest
    @ValueSource(strings = {"separator", "next", "stale", "interrupt"})
    void missingBodyRemainsIncompleteAtEveryBoundary(String boundary) {
        SipTraceParser p = new SipTraceParser(8000);
        assertThat(feed(p, bodyMessage(100, "short\n"))).isEmpty();
        List<SipTraceParser.Block> blocks = switch (boundary) {
            case "separator" -> feed(p, SEP);
            case "next" -> feed(p, "send 100 bytes to udp/[192.0.2.20]:5060 at 12:00:00.2:\n");
            case "stale" -> p.flushStale(Instant.now().plusSeconds(5));
            default -> p.interrupt();
        };
        assertThat(blocks).hasSize(1);
        assertThat(blocks.getFirst().incomplete()).isTrue();
        assertThat(SipMessage.parse(blocks.getFirst(), false).callId()).isEqualTo("body-test");
    }

    @ParameterizedTest
    @ValueSource(strings = {"-1", "abc", "9223372036854775808", "0\nContent-Length: 1", "0\nl: 1"})
    void invalidOrConflictingLengthIsNeverReportedAsComplete(String length) {
        SipTraceParser p = new SipTraceParser(8000);
        List<SipTraceParser.Block> blocks = feed(p,
                "recv 100 bytes from udp/[192.0.2.20]:5060 at 12:00:00.1:\n" + SEP,
                "OPTIONS sip:192.0.2.10 SIP/2.0\nCall-ID: invalid-length\nContent-Length: " + length + "\n\n", SEP);
        assertThat(blocks).hasSize(1);
        assertThat(blocks.getFirst().incomplete()).isTrue();
    }

    @Test
    void missingStartLineOrHeaderTerminatorIsIncompleteEvenWithClosingSeparator() {
        SipTraceParser p = new SipTraceParser(8000);
        List<SipTraceParser.Block> missingStart = feed(p,
                "recv 100 bytes from udp/[192.0.2.20]:5060 at 12:00:00.1:\n" + SEP,
                "Call-ID: missing-start\nContent-Length: 0\n\n", SEP);
        assertThat(missingStart).hasSize(1);
        assertThat(missingStart.getFirst().incomplete()).isTrue();
        List<SipTraceParser.Block> missingBlank = feed(p,
                "recv 100 bytes from udp/[192.0.2.20]:5060 at 12:00:00.1:\n" + SEP,
                "OPTIONS sip:192.0.2.10 SIP/2.0\nCall-ID: missing-blank\nContent-Length: 0\n", SEP);
        assertThat(missingBlank).hasSize(1);
        assertThat(missingBlank.getFirst().incomplete()).isTrue();
    }

    @Test
    void noLengthOrUnfinishedLineCannotUseTimeoutAsProofOfCompletion() {
        SipTraceParser p = new SipTraceParser(8000);
        feed(p, "recv 100 bytes from udp/[192.0.2.20]:5060 at 12:00:00.1:\n" + SEP,
                "OPTIONS sip:192.0.2.10 SIP/2.0\nCall-ID: no-length\n\n");
        assertThat(p.flushStale(Instant.now().plusSeconds(5)).getFirst().incomplete()).isTrue();
        feed(p, bodyMessage(3, "a\n"), "unfinished body line");
        assertThat(p.flushStale(Instant.now().plusSeconds(5)).getFirst().incomplete()).isTrue();
    }

    @Test
    void boundsUnindentedBodyWhileStillCheckingItsFullLength() {
        SipTraceParser p = new SipTraceParser(100);
        feed(p, bodyMessage(1000, "a".repeat(1000) + "\n"));
        SipTraceParser.Block block = p.flushStale(Instant.now().plusSeconds(5)).getFirst();
        assertThat(block.truncated()).isTrue();
        assertThat(block.incomplete()).isFalse();
        assertThat(String.join("\n", block.lines()).length()).isLessThanOrEqualTo(100);
    }

    private static String bodyMessage(int length, String loggedBody) {
        return "recv 300 bytes from udp/[192.0.2.20]:5060 at 12:00:00.1:\n" + SEP
                + "MESSAGE sip:192.0.2.10 SIP/2.0\nCall-ID: body-test\nCSeq: 1 MESSAGE\n"
                + "Content-Length: " + length + "\n\n" + loggedBody;
    }
}
