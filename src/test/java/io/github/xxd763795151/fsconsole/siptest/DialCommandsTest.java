package io.github.xxd763795151.fsconsole.siptest;

import io.github.xxd763795151.fsconsole.common.BizException;
import io.github.xxd763795151.fsconsole.common.MaskUtils;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DialCommandsTest {

    private static final String A = "11111111-1111-1111-1111-111111111111";
    private static final String B = "22222222-2222-2222-2222-222222222222";
    private static final DialCommands.CallerId CID = new DialCommands.CallerId("FSConsoleTest", "0000");

    @Test
    void playbackOnceUsesPlaybackApp() {
        String cmd = DialCommands.playback(7, new DialCommands.Leg(A, "sofia/internal/sip:1000@1.2.3.4:5060;transport=udp", 30),
                CID, 300, AudioSource.parse("/usr/share/freeswitch/sounds/test.wav"), 1);
        assertThat(cmd).isEqualTo("originate {origination_uuid=" + A + ",origination_caller_id_number=0000,"
                + "origination_caller_id_name=FSConsoleTest,originate_timeout=30,ignore_early_media=true,fsc_test_id=7,"
                + "execute_on_answer='sched_hangup +300 ALLOTTED_TIMEOUT'}sofia/internal/sip:1000@1.2.3.4:5060;transport=udp"
                + " &playback(/usr/share/freeswitch/sounds/test.wav)");
    }

    @Test
    void playbackLoopsQuotesTheApplication() {
        String cmd = DialCommands.playback(7, new DialCommands.Leg(A, "sofia/internal/sip:1000@1.2.3.4", 20),
                CID, 120, AudioSource.parse("/tmp/a.wav"), 3);
        assertThat(cmd).endsWith("sofia/internal/sip:1000@1.2.3.4 '&loop_playback(+3 /tmp/a.wav)'");
        assertThat(cmd).contains("originate_timeout=20").contains("sched_hangup +120 ALLOTTED_TIMEOUT");
    }

    @Test
    void bridgeCallsBOnlyAfterAAnswers() {
        String cmd = DialCommands.bridge(9, new DialCommands.Leg(A, "sofia/internal/sip:1000@1.2.3.4", 30),
                new DialCommands.Leg(B, "sofia/external/sip:2000@5.6.7.8:5080", 25), CID, 300);
        assertThat(cmd).startsWith("originate {origination_uuid=" + A)
                .contains("ringback=%(2000\\,4000\\,440\\,480),instant_ringback=true,hangup_after_bridge=true}"
                        + "sofia/internal/sip:1000@1.2.3.4 &bridge({origination_uuid=" + B)
                .contains("originate_timeout=25")
                .endsWith("}sofia/external/sip:2000@5.6.7.8:5080)");
        // 第一个空格之后只有 bridge 一个应用参数，没有额外的 originate 参数
        assertThat(cmd.substring(cmd.indexOf("&bridge(")).contains(" ")).isFalse();
    }

    @Test
    void audioSourceRejectsInjection() {
        String[] bad = {"/tmp/a.wav)' &park", "/tmp/a b.wav", "/tmp/a,b.wav", "/tmp/${x}.wav", "/tmp/../etc/passwd.wav",
                "relative/a.wav", "/tmp/a.exe", "C:\\sounds\\a.wav", "ftp://x/a.wav", "http://h/a.wav b",
                "http://h/a'.wav", "/tmp/a.wav\nbgapi status", ""};
        for (String v : bad) {
            assertThatThrownBy(() -> AudioSource.parse(v)).as(v).isInstanceOf(BizException.class);
        }
        assertThat(AudioSource.parse("C:/sounds/a.wav").kind()).isEqualTo(AudioSource.Kind.LOCAL);
        assertThat(AudioSource.parse("https://cdn.example.com/a.wav?token=abc&x=1").kind()).isEqualTo(AudioSource.Kind.HTTP);
    }

    @Test
    void remoteAudioIsMaskedForDisplay() {
        AudioSource s = AudioSource.parse("https://user:pass@cdn.example.com/a.wav?sig=abc&x=1&access_token=t");
        assertThat(s.masked()).isEqualTo("https://******@cdn.example.com/a.wav?sig=******&x=1&access_token=******");
        assertThat(MaskUtils.maskUrl("http://h/a.wav")).isEqualTo("http://h/a.wav");
    }
}
