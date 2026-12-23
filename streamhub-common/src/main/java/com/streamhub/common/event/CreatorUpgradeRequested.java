package com.streamhub.common.event;

import java.time.Instant;

/**
 * An author's follower count reached the fan-out threshold while still in PUSH mode. The worker switches
 * the author to PULL (one way only, constraint C1). Topic {@link KafkaTopics#CREATOR_UPGRADE}, keyed by
 * author id. Sending it twice is harmless: the upgrade is idempotent.
 */
public record CreatorUpgradeRequested(String eventId, long authorId, long followerCount, Instant occurredAt)
        implements DomainEvent {

    public static CreatorUpgradeRequested of(long authorId, long followerCount, Instant occurredAt) {
        return new CreatorUpgradeRequested(EventIds.next(), authorId, followerCount, occurredAt);
    }

    @Override
    public String partitionKey() {
        return Long.toString(authorId);
    }
}
