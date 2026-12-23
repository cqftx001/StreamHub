package com.streamhub.feed.vo;

import java.time.Instant;
import java.util.List;

/** One page of the following feed. {@code nextCursor} is {@code null} on the last page. */
public record FollowingFeedPage(List<Item> items, String nextCursor) {

    public record Item(String videoId, String authorId, String title, String coverUrl, int durationSeconds,
                       Instant publishedAt) {
    }
}
