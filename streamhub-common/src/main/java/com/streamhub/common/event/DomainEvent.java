package com.streamhub.common.event;

import java.time.Instant;

/**
 * A message that crosses a module or process boundary through Kafka. Every event carries a unique
 * {@link #eventId()} so that consumers can deduplicate, and names the key that decides its partition,
 * so that events about the same entity are consumed in order.
 */
public interface DomainEvent {

    /** Unique id (a random UUID). Consumers use it, or a business key, to stay idempotent. */
    String eventId();

    /** When the change happened, in UTC. */
    Instant occurredAt();

    /** The Kafka record key. Events with the same key go to the same partition and stay ordered. */
    String partitionKey();
}
