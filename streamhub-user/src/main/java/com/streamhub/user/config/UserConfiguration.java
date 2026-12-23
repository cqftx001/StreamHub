package com.streamhub.user.config;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;

import java.util.concurrent.ThreadPoolExecutor;

@Configuration(proxyBeanMethods = false)
@MapperScan("com.streamhub.user.mapper")
@EnableScheduling
public class UserConfiguration {
    // Only wake-up signals are coalesced. Events themselves remain durable in MySQL.
    @Bean(defaultCandidate = false)
    ThreadPoolTaskExecutor userEventExecutor() {
        var executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix("user-outbox-");
        executor.setMaxPoolSize(1);
        executor.setQueueCapacity(1);
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.DiscardPolicy());
        return executor;
    }

    // Database completions cannot share the wake-up queue: that queue drops duplicate signals.
    @Bean(defaultCandidate = false)
    ThreadPoolTaskExecutor userEventCompletionExecutor() {
        var executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix("user-event-completion-");
        executor.setCorePoolSize(2);
        executor.setMaxPoolSize(2);
        executor.setQueueCapacity(200);
        executor.setRejectedExecutionHandler(new ThreadPoolExecutor.CallerRunsPolicy());
        return executor;
    }
}
