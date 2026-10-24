package io.github.xxd763795151.fsconsole.esl.parser;

import io.github.xxd763795151.fsconsole.common.MaskUtils;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class ParsersTest {

    @Test
    void parsesStatus() {
        String text = """
                UP 0 years, 3 days, 4 hours, 12 minutes, 41 seconds, 556 milliseconds, 72 microseconds
                FreeSWITCH (Version 1.10.10 -release 64bit) is ready
                1234 session(s) since startup
                5 session(s) - peak 20, last 5min 3\s
                2 session(s) per Sec out of max 30, peak 4, last 5min 1\s
                1000 session(s) max
                min idle cpu 0.00/98.80
                Current Stack Size/Max 240K/8192K
                """;
        StatusInfo s = StatusParser.parse(text);
        assertThat(s.uptimeSeconds()).isEqualTo(((3 * 24 + 4) * 60 + 12) * 60 + 41L);
        assertThat(s.version()).isEqualTo("1.10.10 -release 64bit");
        assertThat(s.ready()).isTrue();
        assertThat(s.sessionsSinceStartup()).isEqualTo(1234);
        assertThat(s.sessions()).isEqualTo(5);
        assertThat(s.sessionsPeak()).isEqualTo(20);
        assertThat(s.sps()).isEqualTo(2);
        assertThat(s.spsMax()).isEqualTo(30);
        assertThat(s.maxSessions()).isEqualTo(1000);
        assertThat(s.idleCpu()).isEqualTo(98.8);
    }

    @Test
    void parsesCount() {
        assertThat(StatusParser.parseCount("\n17 total.\n")).isEqualTo(17);
        assertThat(StatusParser.parseCount("-ERR")).isNull();
    }

    @Test
    void parsesJsonRows() {
        List<Map<String, String>> rows = JsonParser.rows("{\"row_count\":1,\"rows\":[{\"uuid\":\"a\",\"cid_num\":\"1000\"}]}");
        assertThat(rows).hasSize(1);
        assertThat(rows.getFirst()).containsEntry("uuid", "a").containsEntry("cid_num", "1000");
        assertThat(JsonParser.rows("{\"row_count\":0}")).isEmpty();
        assertThatThrownBy(() -> JsonParser.rows("-ERR no")).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void parsesSofiaStatus() {
        String xml = """
                <?xml version="1.0" encoding="ISO-8859-1"?>
                <profiles>
                <profile><name>internal</name><type>profile</type><data>sip:mod_sofia@10.0.0.5:5060</data><state>RUNNING (2)</state></profile>
                <profile><name>internal</name><type>profile</type><data>sips:mod_sofia@10.0.0.5:5061</data><state>RUNNING (2) (TLS)</state></profile>
                <gateway><name>internal::gw1</name><type>gateway</type><data>sip:gw1@1.2.3.4</data><state>NOREG</state></gateway>
                <alias><name>10.0.0.5</name><type>alias</type><data>internal</data><state>ALIASED</state></alias>
                </profiles>
                """;
        List<SofiaParser.ProfileSummary> profiles = SofiaParser.profiles(xml);
        assertThat(profiles).hasSize(1);
        SofiaParser.ProfileSummary p = profiles.getFirst();
        assertThat(p.name()).isEqualTo("internal");
        assertThat(p.sipIp()).isEqualTo("10.0.0.5");
        assertThat(p.sipPort()).isEqualTo(5060);
        assertThat(p.inUse()).isEqualTo(2);
        assertThat(p.gatewayCount()).isEqualTo(1);
        assertThat(p.aliases()).containsExactly("10.0.0.5");
    }

    /** FreeSWITCH 1.10.13 实际输出：IPv6 Profile、WS/WSS 绑定，网关名不带 profile:: 前缀。 */
    @Test
    void parsesRealWorldSofiaStatus() {
        String xml = """
                <?xml version="1.0" encoding="ISO-8859-1"?>
                <profiles>
                <profile><name>external-ipv6</name><type>profile</type><data>sip:mod_sofia@[::1]:5080</data><state>RUNNING (0)</state></profile>
                <profile><name>external</name><type>profile</type><data>sip:mod_sofia@203.0.113.10:5080</data><state>RUNNING (0)</state></profile>
                <gateway><name>example.com</name><type>gateway</type><data>sip:joeuser@example.com</data><state>NOREG</state></gateway>
                <profile><name>internal</name><type>profile</type><data>sip:mod_sofia@203.0.113.10:5060</data><state>RUNNING (0)</state></profile>
                <profile><name>internal</name><type>profile</type><data>sip:mod_sofia@10.0.0.8:5066;transport=ws</data><state>RUNNING (0) (WS)</state></profile>
                </profiles>
                """;
        List<SofiaParser.ProfileSummary> profiles = SofiaParser.profiles(xml);
        assertThat(profiles).extracting(SofiaParser.ProfileSummary::name).containsExactly("external-ipv6", "external", "internal");
        assertThat(profiles.getFirst().sipIp()).isEqualTo("[::1]");
        assertThat(profiles.getFirst().sipPort()).isEqualTo(5080);
        assertThat(profiles.get(2).sipPort()).isEqualTo(5060);

        List<Map<String, String>> gateways = SofiaParser.gateways(
                "<gateways><gateway><name>example.com</name><profile>external</profile><state>NOREG</state></gateway></gateways>");
        List<SofiaParser.ProfileSummary> counted = SofiaParser.withGatewayCounts(profiles, gateways);
        assertThat(counted).extracting(SofiaParser.ProfileSummary::gatewayCount).containsExactly(0, 1, 0);
    }

    @Test
    void parsesGatewaysAndMasksPassword() {
        String xml = "<gateways><gateway><name>gw1</name><profile>external</profile><password>s3cret</password>"
                + "<state>REGED</state><status>UP</status></gateway></gateways>";
        List<Map<String, String>> gws = SofiaParser.gateways(xml);
        assertThat(gws).hasSize(1);
        assertThat(gws.getFirst()).containsEntry("name", "gw1").containsEntry("profile", "external")
                .containsEntry("password", MaskUtils.MASK);
        assertThat(SofiaParser.gateways("<gateway><name>gw2</name><password>no</password></gateway>").getFirst())
                .containsEntry("password", "no");
    }

    @Test
    void parsesRegistrations() {
        String xml = "<profile><registrations><registration><call-id>c1</call-id><user>1000@d</user>"
                + "<contact>&lt;sip:1000@1.1.1.1&gt;</contact><status>Registered(UDP)(unknown) EXP(2026-10-24 12:00:00) EXPSECS(3540)</status>"
                + "<network-ip>1.1.1.1</network-ip><network-port>5060</network-port><sip-auth-realm>d</sip-auth-realm>"
                + "</registration></registrations></profile>";
        List<SofiaParser.Registration> regs = SofiaParser.registrations("internal", xml);
        assertThat(regs).hasSize(1);
        assertThat(regs.getFirst().user()).isEqualTo("1000@d");
        assertThat(regs.getFirst().contact()).isEqualTo("<sip:1000@1.1.1.1>");
        assertThat(regs.getFirst().expires()).isEqualTo("2026-10-24 12:00:00");
        assertThat(regs.getFirst().expiresInSeconds()).isEqualTo(3540);
    }

    @Test
    void rejectsXmlEntities() {
        String evil = "<?xml version=\"1.0\"?><!DOCTYPE x [<!ENTITY e SYSTEM \"file:///etc/passwd\">]><gateways>&e;</gateways>";
        assertThatThrownBy(() -> SofiaParser.gateways(evil)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void parsesModules() {
        String json = "{\"row_count\":3,\"rows\":[{\"type\":\"api\",\"name\":\"sofia\",\"ikey\":\"mod_sofia\",\"filename\":\"/m/mod_sofia.so\"},"
                + "{\"type\":\"endpoint\",\"name\":\"sofia\",\"ikey\":\"mod_sofia\",\"filename\":\"/m/mod_sofia.so\"},"
                + "{\"type\":\"api\",\"name\":\"status\",\"ikey\":\"mod_commands\",\"filename\":\"/m/mod_commands.so\"}]}";
        List<ModuleParser.ModuleInfo> modules = ModuleParser.parse(json);
        assertThat(modules).extracting(ModuleParser.ModuleInfo::name).containsExactly("mod_commands", "mod_sofia");
        assertThat(modules.get(1).types()).containsExactly("api", "endpoint");
    }

    @Test
    void masksSensitiveText() {
        assertThat(MaskUtils.maskAuth("register password=abc123 ok")).isEqualTo("register password=****** ok");
        assertThat(MaskUtils.maskAuth("Authorization: Digest username=\"1000\", response=\"abc\""))
                .isEqualTo("Authorization: Digest ******");
        assertThat(MaskUtils.maskPhone("from 13800138000 to 1001")).isEqualTo("from 138******00 to 1001");
        assertThat(MaskUtils.maskPhone("ip 192.168.100.200")).isEqualTo("ip 192.168.100.200");
    }
}
