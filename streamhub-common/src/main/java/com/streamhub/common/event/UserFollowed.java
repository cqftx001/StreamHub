package com.streamhub.common.event;

import java.time.Instant;

/** {@code followerId} started following {@code followeeId}. See {@link FollowEvent}. */
public record UserFollowed(String eventId, long followerId, long followeeId, Instant occurredAt) implements FollowEvent {

    public static UserFollowed of(long followerId, long followeeId, Instant occurredAt) {
        return new UserFollowed(EventIds.next(), followerId, followeeId, occurredAt);
    }
}
