package com.streamhub.common.event;

import java.time.Instant;

/**
 * A like or unlike that already changed the Redis relation set (Write-Behind, flow ③). The worker
 * persists it in batches. Topic {@link KafkaTopics#INTERACTION_LIKE}, keyed by video id, so the likes
 * and unlikes of one video are applied in order.
 *
 * @param delta {@code +1} for like, {@code -1} for unlike
 */
public record LikeChanged(String eventId, long videoId, long userId, int delta, Instant occurredAt)
        implements DomainEvent {

    public LikeChanged {
        if (delta != 1 && delta != -1) {
            throw new IllegalArgumentException("delta must be +1 or -1, got " + delta);
        }
    }

    public static LikeChanged like(long videoId, long userId, Instant occurredAt) {
        return new LikeChanged(EventIds.next(), videoId, userId, 1, occurredAt);
    }

    public static LikeChanged unlike(long videoId, long userId, Instant occurredAt) {
        return new LikeChanged(EventIds.next(), videoId, userId, -1, occurredAt);
    }

    @Override
    public String partitionKey() {
        return Long.toString(videoId);
    }
}
