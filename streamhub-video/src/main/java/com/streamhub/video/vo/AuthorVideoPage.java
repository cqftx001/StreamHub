package com.streamhub.video.vo;

import java.time.Instant;
import java.util.List;

public record AuthorVideoPage(List<Item> items, String nextCursor) {
    public record Item(String videoId, String title, String coverUrl, int durationSeconds, Instant publishedAt) {
    }
}
