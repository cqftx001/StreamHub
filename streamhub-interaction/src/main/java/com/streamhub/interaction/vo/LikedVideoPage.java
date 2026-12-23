package com.streamhub.interaction.vo;

import java.time.Instant;
import java.util.List;

/** Videos the current user liked, newest like first. {@code nextCursor} is {@code null} on the last page. */
public record LikedVideoPage(List<Item> items, String nextCursor) {

    public record Item(String videoId, String authorId, String title, String coverUrl, int durationSeconds,
                       Instant likedAt) {
    }
}
