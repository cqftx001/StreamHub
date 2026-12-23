package com.streamhub.video.vo;

import java.time.Instant;

public record VideoDetail(String videoId, String authorId, String title, String playbackUrl, String coverUrl,
                          int durationSeconds, Instant publishedAt, long likeCount, long commentCount,
                          long favoriteCount, long playCount) {
}
