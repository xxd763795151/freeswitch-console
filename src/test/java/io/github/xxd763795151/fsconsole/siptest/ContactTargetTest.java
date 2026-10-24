package io.github.xxd763795151.fsconsole.siptest;

import io.github.xxd763795151.fsconsole.common.BizException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ContactTargetTest {

    @Test
    void dialsTheContactUriDirectly() {
        ContactTarget t = ContactTarget.parse("internal", "\"1000\" <sip:1000@192.168.1.20:5060>",
                "Registered(UDP)(unknown) EXP(2099-01-01 00:00:00) EXPSECS(3540)", "192.168.1.20", "5060");
        assertThat(t.dialString()).isEqualTo("sofia/internal/sip:1000@192.168.1.20:5060;transport=udp");
        assertThat(t.fsPath()).isNull();
    }

    @Test
    void natRegistrationRoutesViaSourceAddress() {
        ContactTarget t = ContactTarget.parse("internal",
                "\"1001\" <sip:1001@10.0.0.8:5060;rinstance=abc;fs_nat=yes;fs_path=<sip:1.2.3.4:40000;transport=udp>>",
                "Registered(UDP-NAT)(unknown) EXP(2099-01-01 00:00:00)", "1.2.3.4", "40000");
        // 原 fs_path / fs_nat / rinstance 被丢弃，按来源地址重新生成
        assertThat(t.dialString())
                .isEqualTo("sofia/internal/sip:1001@10.0.0.8:5060;transport=udp;fs_path=<sip:1.2.3.4:40000;transport=udp>");
    }

    @Test
    void sourceAddressMismatchAddsFsPath() {
        ContactTarget t = ContactTarget.parse("internal", "<sip:1002@192.168.1.31:5062;transport=tcp>",
                "Registered(TCP)(unknown)", "203.0.113.9", "61000");
        assertThat(t.transport()).isEqualTo("tcp");
        assertThat(t.dialString())
                .isEqualTo("sofia/internal/sip:1002@192.168.1.31:5062;transport=tcp;fs_path=<sip:203.0.113.9:61000;transport=tcp>");
    }

    @Test
    void supportsIpv6AndMissingPort() {
        ContactTarget t = ContactTarget.parse("internal-ipv6", "<sip:2000@[2001:db8::10]>", "Registered(UDP)",
                "2001:db8::10", "5060");
        assertThat(t.dialString()).isEqualTo("sofia/internal-ipv6/sip:2000@[2001:db8::10];transport=udp");
    }

    @Test
    void multipleContactsOfOneUserResolveToDifferentTargets() {
        ContactTarget a = ContactTarget.parse("internal", "\"1002\" <sip:1002@192.168.1.30:5060>", "Registered(UDP)",
                "192.168.1.30", "5060");
        ContactTarget b = ContactTarget.parse("internal", "\"1002\" <sip:1002@192.168.1.31:5062;transport=tcp>",
                "Registered(TCP)", "192.168.1.31", "5062");
        assertThat(a.dialString()).isNotEqualTo(b.dialString());
        assertThat(a.dialString()).contains("192.168.1.30:5060").doesNotContain("192.168.1.31");
    }

    @Test
    void rejectsUnsafeOrUnparseableContacts() {
        String[] bad = {
                "<sip:1000@1.2.3.4:5060 &park()>",
                "<sip:10,00@1.2.3.4>",
                "<sip:1000@1.2.3.4;x='y'>",
                "<sip:1000@1.2.3.4;transport=sctp>",
                "<tel:+8613800138000>",
                "<sip:1000@{evil}>",
                "<sip:1000@1.2.3.4:99999>",
                "<sip:1000@1.2.3.4",
                ""};
        for (String c : bad) {
            assertThatThrownBy(() -> ContactTarget.parse("internal", c, "Registered(UDP)", "1.2.3.4", "5060"))
                    .as(c).isInstanceOf(BizException.class).hasMessageContaining("不会改为呼叫整个分机");
        }
        assertThatThrownBy(() -> ContactTarget.parse("bad profile", "<sip:1000@1.2.3.4>", null, null, null))
                .isInstanceOf(BizException.class);
    }

    @Test
    void natWithoutSourceAddressIsRejected() {
        assertThatThrownBy(() -> ContactTarget.parse("internal", "<sip:1000@10.0.0.8;fs_nat=yes>", "Registered(UDP-NAT)",
                null, null)).isInstanceOf(BizException.class);
    }
}
