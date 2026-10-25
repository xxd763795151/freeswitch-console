package io.github.xxd763795151.fsconsole.collector;

import io.github.xxd763795151.fsconsole.esl.parser.ModuleParser;
import org.junit.jupiter.api.Test;

import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

class CapabilityServiceTest {

    @Test
    void unknownWhenNotProbed() {
        assertThat(CapabilityService.item(Capability.SOFIA, null, null).status()).isEqualTo(Capability.Status.UNKNOWN);
        assertThat(CapabilityService.item(Capability.SOFIA, Set.of("sofia"), null).status())
                .isEqualTo(Capability.Status.UNKNOWN);
    }

    @Test
    void supportedOnlyWhenModulesAndApisPresent() {
        Set<String> modules = Set.of("mod_sofia", "mod_commands");
        assertThat(CapabilityService.item(Capability.SOFIA, Set.of("sofia", "status"), modules).status())
                .isEqualTo(Capability.Status.SUPPORTED);
        CapabilityService.Item missing = CapabilityService.item(Capability.SOFIA, Set.of("status"), Set.of("mod_commands"));
        assertThat(missing.status()).isEqualTo(Capability.Status.UNSUPPORTED);
        assertThat(missing.detail()).contains("mod_sofia").contains("sofia");
        assertThat(CapabilityService.item(Capability.HTTP_AUDIO, Set.of(), Set.of("mod_sofia")).status())
                .isEqualTo(Capability.Status.UNSUPPORTED);
    }

    @Test
    void apiNamesComeFromShowModules() {
        String json = "{\"row_count\":3,\"rows\":["
                + "{\"type\":\"api\",\"name\":\"sofia\",\"ikey\":\"mod_sofia\",\"filename\":\"/m/mod_sofia.so\"},"
                + "{\"type\":\"endpoint\",\"name\":\"sofia\",\"ikey\":\"mod_sofia\",\"filename\":\"/m/mod_sofia.so\"},"
                + "{\"type\":\"api\",\"name\":\"status\",\"ikey\":\"mod_commands\",\"filename\":\"/m/mod_commands.so\"}]}";
        assertThat(ModuleParser.apiNames(json)).containsExactly("sofia", "status");
    }
}
