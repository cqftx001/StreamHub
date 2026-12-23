package com.streamhub.common.event;

import java.time.Instant;

/**
 * The author deleted a video. Consumers remove it from timelines, pools and caches. Topic
 * {@link KafkaTopics#VIDEO_DELETED}, keyed by video id. Because it is a different topic from
 * {@link VideoPublished}, a consumer may see the delete first and must re-check the video status
 * before fanning out.
 */
public record VideoDeleted(String eventId, long videoId, long authorId, Instant occurredAt) implements DomainEvent {

    public static VideoDeleted of(long videoId, long authorId, Instant occurredAt) {
        return new VideoDeleted(EventIds.next(), videoId, authorId, occurredAt);
    }

    @Override
    public String partitionKey() {
        return Long.toString(videoId);
    }
}
