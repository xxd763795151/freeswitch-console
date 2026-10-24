package io.github.xxd763795151.fsconsole;

import com.baomidou.mybatisplus.core.mapper.BaseMapper;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.context.properties.ConfigurationPropertiesScan;
import org.springframework.scheduling.annotation.EnableScheduling;

@SpringBootApplication
@ConfigurationPropertiesScan
@EnableScheduling
@MapperScan(basePackages = "io.github.xxd763795151.fsconsole", markerInterface = BaseMapper.class)
public class FsConsoleApplication {

    public static void main(String[] args) {
        SpringApplication.run(FsConsoleApplication.class, args);
    }
}
