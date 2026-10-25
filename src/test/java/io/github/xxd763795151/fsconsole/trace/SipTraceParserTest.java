package io.github.xxd763795151.fsconsole.trace;

import org.junit.jupiter.api.Test;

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
}
