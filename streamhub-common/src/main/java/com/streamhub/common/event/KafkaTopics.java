package com.streamhub.common.event;

import java.util.List;

/**
 * Every Kafka topic in the system. Each topic has a dead-letter topic named
 * {@code <topic>.DLQ}; records land there after the shared retry policy gives up.
 */
public final class KafkaTopics {

    /** {@link VideoUploaded}: video module → transcoder. */
    public static final String VIDEO_UPLOADED = "video.uploaded";
    /** {@link VideoPublished}: transcoder → feed fan-out and new-video pool. */
    public static final String VIDEO_PUBLISHED = "video.published";
    /** {@link VideoDeleted}: video module → feed and caches. */
    public static final String VIDEO_DELETED = "video.deleted";
    /** {@link UserFollowed} and {@link UserUnfollowed}: user module → feed. */
    public static final String USER_FOLLOW = "user.follow";
    /** {@link CreatorUpgradeRequested}: user module → worker (PUSH → PULL). */
    public static final String CREATOR_UPGRADE = "creator.upgrade";
    /** {@link LikeChanged}: interaction module → worker (batched persistence). */
    public static final String INTERACTION_LIKE = "interaction.like";
    /** {@link BehaviorEvent}: interaction module → worker (hot score). */
    public static final String BEHAVIOR_EVENT = "behavior.event";

    public static final String DLQ_SUFFIX = ".DLQ";

    /** All business topics, without their dead-letter topics. */
    public static final List<String> ALL = List.of(VIDEO_UPLOADED, VIDEO_PUBLISHED, VIDEO_DELETED, USER_FOLLOW,
            CREATOR_UPGRADE, INTERACTION_LIKE, BEHAVIOR_EVENT);

    private KafkaTopics() {
    }

    public static String dlq(String topic) {
        return topic + DLQ_SUFFIX;
    }
}
