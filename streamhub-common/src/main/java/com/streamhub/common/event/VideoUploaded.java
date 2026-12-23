package com.streamhub.common.event;

import java.time.Instant;

/**
 * Upload finished and the video is waiting to be transcoded (status TRANSCODING). Sent by the video
 * module after commit; consumed by streamhub-transcoder. Topic {@link KafkaTopics#VIDEO_UPLOADED},
 * keyed by video id.
 *
 * @param objectKey key of the original file in object storage
 */
public record VideoUploaded(String eventId, long videoId, long authorId, String objectKey, Instant occurredAt)
        implements DomainEvent {

    public static VideoUploaded of(long videoId, long authorId, String objectKey, Instant occurredAt) {
        return new VideoUploaded(EventIds.next(), videoId, authorId, objectKey, occurredAt);
    }

    @Override
    public String partitionKey() {
        return Long.toString(videoId);
    }
}
