package io.github.xxd763795151.fsconsole.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

@ConfigurationProperties(prefix = "fsconsole")
public record FsConsoleProperties(
        @DefaultValue("./data") String dataDir,
        @DefaultValue Security security,
        @DefaultValue Esl esl) {

    public record Security(String secretKey, String initAdminPassword) {
    }

    public record Esl(
            @DefaultValue("5m") Duration jobTimeout,
            @DefaultValue("1s") Duration reconnectInitialDelay,
            @DefaultValue("300ms") Duration startupStagger,
            @DefaultValue("0") int ioThreads) {
    }
}
