package com.streamhub.common.port;

import java.time.Instant;

/**
 * What other modules need to show or rank a video. Counters are separate ({@link VideoCounterQuery}).
 *
 * @param publishedAt {@code null} until the video is published
 */
public record VideoSummary(long videoId, long authorId, String title, String coverUrl, int durationSeconds,
                           boolean published, Instant publishedAt) {
}
