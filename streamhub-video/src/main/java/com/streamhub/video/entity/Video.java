package com.streamhub.video.entity;

import com.streamhub.common.event.VideoUploaded;

import java.time.Instant;

public record Video(long id, long authorId, String title, String md5, long sizeBytes, String objectKey,
                    String uploadId, String status, String eventId, Instant createdAt) {
    public VideoUploaded uploaded() {
        return new VideoUploaded(eventId, id, authorId, objectKey, createdAt);
    }
}
