package com.streamhub.common.event;

import java.time.Instant;

/**
 * A video became visible (status PUBLISHED). Sent by the transcoder; consumed by the feed fan-out
 * (flow ①) and the new-video pool (flow ②). Topic {@link KafkaTopics#VIDEO_PUBLISHED}, keyed by
 * video id. {@code occurredAt} is the publish time and is used as the feed score.
 */
public record VideoPublished(String eventId, long videoId, long authorId, Instant occurredAt) implements DomainEvent {

    public static VideoPublished of(long videoId, long authorId, Instant publishedAt) {
        return new VideoPublished(EventIds.next(), videoId, authorId, publishedAt);
    }

    @Override
    public String partitionKey() {
        return Long.toString(videoId);
    }
}
