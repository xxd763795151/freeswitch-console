package io.github.xxd763795151.fsconsole.esl;

import io.github.xxd763795151.esl.connection.EslResources;
import io.github.xxd763795151.fsconsole.config.FsConsoleProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class EslResourcesConfig {

    /** 所有节点连接共享的 Netty IO 线程与虚拟线程 worker；在所有连接关闭后由容器关闭。 */
    @Bean(destroyMethod = "close")
    public EslResources eslResources(FsConsoleProperties properties) {
        EslResources.Builder builder = EslResources.builder()
                .virtualThreads(true)
                .threadNamePrefix("esl");
        if (properties.esl().ioThreads() > 0) {
            builder.ioThreads(properties.esl().ioThreads());
        }
        return builder.build();
    }
}
