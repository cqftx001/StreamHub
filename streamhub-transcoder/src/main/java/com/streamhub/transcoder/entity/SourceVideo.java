package com.streamhub.transcoder.entity;

public record SourceVideo(long id, long authorId, String objectKey, String md5, long sizeBytes) {
}
