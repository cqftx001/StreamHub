package com.streamhub.common.messaging;

import com.streamhub.common.event.DomainEvent;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.kafka.core.KafkaOperations;

import java.util.Objects;
import java.util.concurrent.CompletableFuture;

/** {@link EventPublisher} backed by the application's {@link KafkaOperations}. */
public class KafkaEventPublisher implements EventPublisher {

    private static final Logger log = LoggerFactory.getLogger(KafkaEventPublisher.class);

    private final KafkaOperations<Object, Object> kafka;

    public KafkaEventPublisher(KafkaOperations<Object, Object> kafka) {
        this.kafka = kafka;
    }

    @Override
    public CompletableFuture<Void> publish(String topic, DomainEvent event) {
        Objects.requireNonNull(topic, "topic");
        Objects.requireNonNull(event, "event");
        return kafka.send(topic, event.partitionKey(), event)
                .whenComplete((result, error) -> {
                    if (error != null) {
                        log.warn("Kafka send failed: topic={} type={} eventId={}", topic,
                                event.getClass().getSimpleName(), event.eventId(), error);
                    }
                })
                .thenApply(result -> null);
    }
}
