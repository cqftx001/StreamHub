package com.streamhub.video.service;

import com.streamhub.common.redis.RedisKeys;
import com.streamhub.video.cache.VideoCache;
import com.streamhub.video.entity.VideoMetadata;
import com.streamhub.video.error.VideoErrorCode;
import com.streamhub.video.error.VideoException;
import com.streamhub.video.mapper.VideoDetailMapper;
import com.streamhub.video.vo.AuthorVideoPage;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.Comparator;
import java.util.List;

@Service
public class AuthorVideoService {
    private static final Comparator<VideoMetadata> NEWEST = Comparator.comparing(VideoMetadata::publishedAt)
            .thenComparingLong(VideoMetadata::id).reversed();
    private final RedissonClient redis;
    private final VideoCache cache;
    private final VideoDetailMapper mapper;
    private final VideoUrls urls;

    public AuthorVideoService(RedissonClient redis, VideoCache cache, VideoDetailMapper mapper, VideoUrls urls) {
        this.redis = redis;
        this.cache = cache;
        this.mapper = mapper;
        this.urls = urls;
    }

    public AuthorVideoPage page(long author, String cursor, int size) {
        if (size < 1 || size > 100) {
            throw new VideoException(VideoErrorCode.INVALID_PAGE);
        }
        Cursor start = Cursor.parse(cursor);
        var rows = recent(author, start, size);
        if (rows.size() <= size) {
            // A trimmed or not-yet-populated timeline cannot establish the end of a page.
            rows = mapper.byAuthor(author, start.time(), start.id(), size + 1);
        }
        var items = rows.stream().limit(size).map(v -> new AuthorVideoPage.Item(Long.toString(v.id()),
                v.title(), urls.sign(v.coverKey()), v.durationSeconds(), v.publishedAt())).toList();
        String next = null;
        if (rows.size() > size) {
            var last = rows.get(size - 1);
            next = last.publishedAt().toEpochMilli() + ":" + last.id();
        }
        return new AuthorVideoPage(items, next);
    }

    private List<VideoMetadata> recent(long author, Cursor start, int size) {
        double upper = start.time() == null ? Double.POSITIVE_INFINITY : start.time().toEpochMilli();
        int limit = size + 2;
        var outbox = redis.<String>getScoredSortedSet(RedisKeys.outbox(author));
        var entries = outbox.entryRangeReversed(0, true, upper, true, 0, limit);
        if (entries.size() <= size) {
            return List.of();
        }
        // Redis resolves score ties lexically. Never cut a tied millisecond in the middle of a batch.
        double boundary = entries.stream().mapToDouble(e -> e.getScore()).min().orElseThrow();
        var ids = entries.stream().filter(e -> entries.size() < limit || e.getScore() > boundary)
                .map(e -> Long.parseLong(e.getValue())).toList();
        return cache.find(ids).values().stream().filter(v -> v.authorId() == author && start.includes(v))
                .sorted(NEWEST).toList();
    }

    private record Cursor(Instant time, long id) {
        static Cursor parse(String cursor) {
            if (cursor == null) {
                return new Cursor(null, 0);
            }
            if (!cursor.matches("[0-9]{1,15}:[1-9][0-9]{0,18}")) {
                throw new VideoException(VideoErrorCode.INVALID_PAGE);
            }
            try {
                String[] parts = cursor.split(":");
                long millis = Long.parseLong(parts[0]);
                if (millis > 253402300799999L) {
                    throw new VideoException(VideoErrorCode.INVALID_PAGE);
                }
                return new Cursor(Instant.ofEpochMilli(millis), Long.parseLong(parts[1]));
            } catch (NumberFormatException overflow) {
                throw new VideoException(VideoErrorCode.INVALID_PAGE);
            }
        }

        boolean includes(VideoMetadata video) {
            return time == null || video.publishedAt().isBefore(time)
                    || (video.publishedAt().equals(time) && video.id() < id);
        }
    }
}
