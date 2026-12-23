package com.streamhub.common.messaging;

import com.streamhub.common.event.KafkaTopics;
import org.apache.kafka.clients.consumer.ConsumerConfig;
import org.apache.kafka.clients.producer.ProducerConfig;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.ByteArraySerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.apache.kafka.common.serialization.StringSerializer;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnClass;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.boot.kafka.autoconfigure.DefaultKafkaConsumerFactoryCustomizer;
import org.springframework.boot.kafka.autoconfigure.DefaultKafkaProducerFactoryCustomizer;
import org.springframework.boot.kafka.autoconfigure.KafkaAutoConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.kafka.config.TopicBuilder;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.core.KafkaOperations;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.core.ProducerFactory;
import org.springframework.kafka.listener.CommonErrorHandler;
import org.springframework.kafka.listener.DeadLetterPublishingRecoverer;
import org.springframework.kafka.listener.DefaultErrorHandler;
import org.springframework.kafka.support.serializer.ErrorHandlingDeserializer;
import org.springframework.kafka.support.serializer.JacksonJsonDeserializer;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;
import org.springframework.util.backoff.FixedBackOff;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Shared Kafka setup for api, worker and transcoder, so that every service speaks the same wire format:
 *
 * <ul>
 *   <li>String keys, JSON values with a type header; consumers only accept types from
 *       {@code com.streamhub.common.event}.</li>
 *   <li>A record that cannot be deserialized, or that still fails after the configured retries, is
 *       published to {@code <topic>.DLQ} (raw bytes are kept for poison messages).</li>
 *   <li>With {@code streamhub.kafka.declare-topics=true}, every topic and its DLQ is created at startup.</li>
 * </ul>
 */
@AutoConfiguration(before = KafkaAutoConfiguration.class)
@ConditionalOnClass(KafkaTemplate.class)
@EnableConfigurationProperties(KafkaMessagingProperties.class)
public class KafkaMessagingAutoConfiguration {

    static final String TRUSTED_PACKAGES = "com.streamhub.common.event";

    @Bean
    DefaultKafkaProducerFactoryCustomizer streamHubProducerSerialization() {
        return factory -> factory.updateConfigs(Map.of(
                ProducerConfig.KEY_SERIALIZER_CLASS_CONFIG, StringSerializer.class,
                ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, JacksonJsonSerializer.class));
    }

    @Bean
    DefaultKafkaConsumerFactoryCustomizer streamHubConsumerSerialization() {
        return factory -> factory.updateConfigs(Map.of(
                ConsumerConfig.KEY_DESERIALIZER_CLASS_CONFIG, StringDeserializer.class,
                ConsumerConfig.VALUE_DESERIALIZER_CLASS_CONFIG, ErrorHandlingDeserializer.class,
                ErrorHandlingDeserializer.VALUE_DESERIALIZER_CLASS, JacksonJsonDeserializer.class,
                JacksonJsonDeserializer.TRUSTED_PACKAGES, TRUSTED_PACKAGES));
    }

    @Bean
    @ConditionalOnMissingBean
    EventPublisher eventPublisher(KafkaOperations<Object, Object> kafkaTemplate) {
        return new KafkaEventPublisher(kafkaTemplate);
    }

    /**
     * Retries a failing record in place, then sends it to {@code <topic>.DLQ}. Boot wires this bean into
     * the default listener container factory. Deserialization failures skip the retries.
     */
    @Bean
    @ConditionalOnMissingBean(CommonErrorHandler.class)
    DefaultErrorHandler streamHubKafkaErrorHandler(KafkaOperations<Object, Object> kafkaTemplate,
                                                   ProducerFactory<Object, Object> producerFactory,
                                                   KafkaMessagingProperties properties) {
        // Poison records have no deserialized value, only the raw bytes; they need a byte[] template.
        KafkaTemplate<Object, Object> rawTemplate = new KafkaTemplate<>(producerFactory.copyWithConfigurationOverride(
                Map.of(ProducerConfig.VALUE_SERIALIZER_CLASS_CONFIG, ByteArraySerializer.class)));
        Map<Class<?>, KafkaOperations<?, ?>> templates = new LinkedHashMap<>();
        templates.put(byte[].class, rawTemplate);
        templates.put(Object.class, kafkaTemplate);

        DeadLetterPublishingRecoverer recoverer = new DeadLetterPublishingRecoverer(templates,
                (record, error) -> new TopicPartition(KafkaTopics.dlq(record.topic()), -1));
        DefaultErrorHandler handler = new DefaultErrorHandler(recoverer,
                new FixedBackOff(properties.retryInterval().toMillis(), properties.retryAttempts()));
        // ack-mode is manual: commit the offset of a record once it has been sent to the DLQ.
        handler.setCommitRecovered(true);
        return handler;
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnProperty(name = "streamhub.kafka.declare-topics", havingValue = "true")
    static class TopicDeclarations {

        @Bean
        KafkaAdmin.NewTopics streamHubTopics(KafkaMessagingProperties properties) {
            List<org.apache.kafka.clients.admin.NewTopic> topics = new ArrayList<>();
            for (String topic : KafkaTopics.ALL) {
                for (String name : List.of(topic, KafkaTopics.dlq(topic))) {
                    topics.add(TopicBuilder.name(name)
                            .partitions(properties.partitions())
                            .replicas(properties.replicas())
                            .build());
                }
            }
            return new KafkaAdmin.NewTopics(topics.toArray(org.apache.kafka.clients.admin.NewTopic[]::new));
        }
    }
}
