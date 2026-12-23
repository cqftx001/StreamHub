package com.streamhub.common.event;

import java.time.Instant;

/** {@code followerId} stopped following {@code followeeId}. See {@link FollowEvent}. */
public record UserUnfollowed(String eventId, long followerId, long followeeId, Instant occurredAt)
        implements FollowEvent {

    public static UserUnfollowed of(long followerId, long followeeId, Instant occurredAt) {
        return new UserUnfollowed(EventIds.next(), followerId, followeeId, occurredAt);
    }
}
