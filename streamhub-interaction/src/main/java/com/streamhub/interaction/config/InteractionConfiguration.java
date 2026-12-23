package com.streamhub.interaction.config;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Configuration;

@Configuration(proxyBeanMethods = false)
@MapperScan("com.streamhub.interaction.mapper")
public class InteractionConfiguration {
}
