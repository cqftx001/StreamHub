package com.streamhub.worker;

import org.apache.ibatis.annotations.Mapper;
import org.mybatis.spring.annotation.MapperScan;
import org.springframework.boot.SpringApplication;
import org.springframework.boot.SpringBootConfiguration;
import org.springframework.boot.autoconfigure.AutoConfigurationExcludeFilter;
import org.springframework.boot.autoconfigure.EnableAutoConfiguration;
import org.springframework.boot.context.TypeExcludeFilter;
import org.springframework.context.annotation.ComponentScan;
import org.springframework.context.annotation.FilterType;

/**
 * Lightweight Kafka consumers: fan-out, creator upgrade, like write-behind, heat score, compensation and reconciliation.
 *
 * <p>The worker puts business modules on its classpath only for their {@code common.port} implementations.
 * Their HTTP controllers are not scanned (the worker has no authentication filter), and neither is the user
 * module's event relay: the api runs it, and the api is also the only process that runs Flyway.
 *
 * <p>The user module declares its own {@code @MapperScan}, which turns off MyBatis' automatic scan of
 * {@code @Mapper} interfaces, so the worker's own mappers are registered explicitly.
 */
@SpringBootConfiguration
@MapperScan(basePackages = "com.streamhub.worker", annotationClass = Mapper.class)
@EnableAutoConfiguration
@ComponentScan(basePackages = "com.streamhub", excludeFilters = {
        @ComponentScan.Filter(type = FilterType.CUSTOM, classes = TypeExcludeFilter.class),
        @ComponentScan.Filter(type = FilterType.CUSTOM, classes = AutoConfigurationExcludeFilter.class),
        @ComponentScan.Filter(type = FilterType.REGEX, pattern = "com\\.streamhub\\.(?!worker\\.)[a-z]+\\.controller\\..*"),
        @ComponentScan.Filter(type = FilterType.REGEX, pattern = "com\\.streamhub\\.user\\.service\\.UserEventDispatcher")})
public class StreamHubWorkerApplication {

    public static void main(String[] args) {
        SpringApplication.run(StreamHubWorkerApplication.class, args);
    }
}
