package com.streamhub.common.messaging;

import com.streamhub.common.event.DomainEvent;

import java.util.concurrent.CompletableFuture;

/**
 * Sends a {@link DomainEvent} to Kafka, keyed by {@link DomainEvent#partitionKey()}.
 *
 * <p>The returned future completes when the broker acknowledged the record ({@code acks=all}). Callers
 * that must not lose the event attach a fallback on failure: a compensation row, a
 * retry, or a status that a scheduled scan picks up again.
 */
public interface EventPublisher {

    CompletableFuture<Void> publish(String topic, DomainEvent event);
}
