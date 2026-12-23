package com.streamhub.common.event;

import java.time.Instant;

/**
 * A viewing behaviour. Topic {@link KafkaTopics#BEHAVIOR_EVENT}, keyed by video id so that the hot-score
 * aggregation for one video happens in one consumer.
 *
 * @param dwellMillis time on screen; only meaningful for {@link BehaviorType#DWELL}, otherwise 0
 */
public record BehaviorEvent(String eventId, long videoId, long userId, BehaviorType type, long dwellMillis,
                            Instant occurredAt) implements DomainEvent {

    public static BehaviorEvent of(long videoId, long userId, BehaviorType type, long dwellMillis,
                                   Instant occurredAt) {
        return new BehaviorEvent(EventIds.next(), videoId, userId, type, dwellMillis, occurredAt);
    }

    @Override
    public String partitionKey() {
        return Long.toString(videoId);
    }
}
