package com.streamhub.video.entity;

import java.time.Instant;

/** Only stable object keys go into the shared cache. Signed URLs and counters are generated on read. */
public record VideoMetadata(long id, long authorId, String title, Instant publishedAt,
                            String playbackKey, String coverKey, int durationSeconds) {
}
