package com.streamhub.transcoder.config;

import org.mybatis.spring.annotation.MapperScan;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.ContainerPostProcessor;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.concurrent.ThreadPoolTaskExecutor;
import software.amazon.awssdk.core.checksums.RequestChecksumCalculation;
import software.amazon.awssdk.regions.Region;
import software.amazon.awssdk.services.s3.S3Client;

import java.net.URI;
import java.time.Duration;
import java.util.concurrent.Semaphore;

@Configuration(proxyBeanMethods = false)
@EnableScheduling
@MapperScan("com.streamhub.transcoder.mapper")
public class TranscoderConfiguration {
    @Bean
    Semaphore transcodeSlots(@Value("${streamhub.transcoder.max-concurrency:0}") int configured) {
        return new Semaphore(configured > 0 ? configured : Runtime.getRuntime().availableProcessors(), true);
    }

    @Bean
    ContainerPostProcessor<Object, Object, ConcurrentMessageListenerContainer<Object, Object>> uploadAsyncAcks() {
        return container -> container.getContainerProperties().setAsyncAcks(true);
    }

    // One in-flight record per poller. The semaphore separately limits expensive jobs across partitions.
    @Bean(defaultCandidate = false)
    ThreadPoolTaskExecutor transcodeExecutor(@Value("${streamhub.kafka.partitions:6}") int partitions) {
        var executor = new ThreadPoolTaskExecutor();
        executor.setThreadNamePrefix("transcode-job-");
        executor.setCorePoolSize(partitions);
        executor.setMaxPoolSize(partitions);
        executor.setQueueCapacity(partitions);
        executor.setWaitForTasksToCompleteOnShutdown(true);
        executor.setAwaitTerminationSeconds(30);
        return executor;
    }

    @Bean
    S3Client transcodeStorage(@Value("${streamhub.storage.endpoint:http://localhost:9000}") URI endpoint) {
        return S3Client.builder().endpointOverride(endpoint).region(Region.US_EAST_1).forcePathStyle(true)
                .requestChecksumCalculation(RequestChecksumCalculation.WHEN_REQUIRED)
                .overrideConfiguration(c -> c.apiCallTimeout(Duration.ofMinutes(3))).build();
    }
}
