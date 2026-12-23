package com.streamhub.common.messaging;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * {@code streamhub.kafka.*}: shared Kafka settings for every service.
 *
 * @param declareTopics create all topics and their DLQs at startup (only streamhub-api turns this on)
 * @param partitions    partitions per topic when declaring
 * @param replicas      replication factor when declaring (1 for the single-broker dev setup)
 * @param retryAttempts how many times a failing record is retried before it goes to {@code <topic>.DLQ}
 * @param retryInterval pause between retries
 */
@ConfigurationProperties("streamhub.kafka")
public record KafkaMessagingProperties(boolean declareTopics, Integer partitions, Short replicas, Integer retryAttempts,
                                       Duration retryInterval) {

    public KafkaMessagingProperties {
        partitions = partitions == null ? 6 : partitions;
        replicas = replicas == null ? 1 : replicas;
        retryAttempts = retryAttempts == null ? 3 : retryAttempts;
        retryInterval = retryInterval == null ? Duration.ofMillis(500) : retryInterval;
    }
}
