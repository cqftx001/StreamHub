package com.streamhub.common.event;

/**
 * Follow and unfollow share topic {@link KafkaTopics#USER_FOLLOW} and are keyed by the follower id,
 * so one user's follow and unfollow actions are consumed in the order they happened. A consumer
 * receives both types; the JSON type header tells them apart.
 */
public sealed interface FollowEvent extends DomainEvent permits UserFollowed, UserUnfollowed {

    long followerId();

    long followeeId();

    @Override
    default String partitionKey() {
        return Long.toString(followerId());
    }
}
