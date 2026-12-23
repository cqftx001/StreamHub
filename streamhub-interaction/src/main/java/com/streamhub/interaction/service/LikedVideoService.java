package com.streamhub.interaction.service;

import com.streamhub.common.port.VideoQuery;
import com.streamhub.common.port.VideoSummary;
import com.streamhub.interaction.entity.LikedVideo;
import com.streamhub.interaction.mapper.LikeMapper;
import com.streamhub.interaction.vo.LikedVideoPage;
import org.springframework.stereotype.Service;

import java.time.DateTimeException;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Map;

/**
 * "Videos I liked", read from the persisted relation ({@code interaction_like_record}). Likes are
 * written behind through Kafka, so a like shows up here after the worker persists it (normally within
 * seconds). Deleted or unpublished videos are left out of the page.
 */
@Service
public class LikedVideoService {
    // MySQL DATETIME(6) stops at 9999-12-31 23:59:59.999999; a larger cursor would fail in the query.
    private static final long MAX_CURSOR_MICROS = ChronoUnit.MICROS.between(Instant.EPOCH,
            LocalDateTime.of(9999, 12, 31, 23, 59, 59, 999_999_000).toInstant(ZoneOffset.UTC));
    private final LikeMapper likes;
    private final VideoQuery videos;

    public LikedVideoService(LikeMapper likes, VideoQuery videos) {
        this.likes = likes;
        this.videos = videos;
    }

    public LikedVideoPage list(long user, String cursor, int size) {
        Paging.checkSize(size);
        LocalDateTime beforeAt = null;
        long beforeVideo = 0;
        if (cursor != null && !cursor.isEmpty()) {
            var parts = cursor.split("_", -1);
            try {
                if (parts.length != 2) {
                    throw Paging.invalid();
                }
                long micros = Long.parseLong(parts[0]);
                beforeVideo = Long.parseLong(parts[1]);
                if (micros < 0 || micros > MAX_CURSOR_MICROS || beforeVideo <= 0) {
                    throw Paging.invalid();
                }
                beforeAt = LocalDateTime.ofEpochSecond(Math.floorDiv(micros, 1_000_000),
                        (int) Math.floorMod(micros, 1_000_000) * 1000, ZoneOffset.UTC);
            } catch (NumberFormatException | DateTimeException bad) {
                throw Paging.invalid();
            }
        }
        var rows = likes.likedVideos(user, beforeAt, beforeVideo, size + 1);
        boolean more = rows.size() > size;
        var page = more ? rows.subList(0, size) : rows;
        var summaries = page.isEmpty() ? Map.<Long, VideoSummary>of()
                : videos.findSummaries(page.stream().map(LikedVideo::videoId).toList());
        var items = new ArrayList<LikedVideoPage.Item>();
        for (var like : page) {
            var video = summaries.get(like.videoId());
            if (video != null && video.published()) {
                items.add(new LikedVideoPage.Item(Long.toString(video.videoId()), Long.toString(video.authorId()),
                        video.title(), video.coverUrl(), video.durationSeconds(),
                        like.likedAt().toInstant(ZoneOffset.UTC)));
            }
        }
        return new LikedVideoPage(items, more ? cursorOf(page.getLast()) : null);
    }

    private static String cursorOf(LikedVideo last) {
        Instant at = last.likedAt().toInstant(ZoneOffset.UTC);
        long micros = ChronoUnit.MICROS.between(Instant.EPOCH, at);
        return micros + "_" + last.videoId();
    }
}
