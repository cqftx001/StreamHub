package com.streamhub.feed.service;

import com.streamhub.common.redis.RedisKeys;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.connection.Limit;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.zset.Tuple;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations.TypedTuple;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Set;

/**
 * Redis reads of the following feed. Every command reads one key; reading many timelines at once uses a
 * pipeline, which Lettuce routes key by key to the owning cluster nodes (no cross-slot command, C6).
 */
@Component
class TimelineReader {
    private final StringRedisTemplate redis;

    TimelineReader(StringRedisTemplate redis) {
        this.redis = redis;
    }

    Set<Long> pullAuthors(long userId) {
        var members = redis.opsForSet().members(RedisKeys.pullFollow(userId));
        if (members == null) {
            return Set.of();
        }
        var authors = new java.util.HashSet<Long>();
        for (String member : members) {
            authors.add(Long.parseLong(member));
        }
        return authors;
    }

    /**
     * For each key, entries with score at most {@code maxScore}, newest first, skipping {@code offsets[i]}
     * and returning at most {@code count}. One round trip for all keys.
     */
    List<List<TimelineEntry>> read(List<String> keys, double maxScore, long[] offsets, int count) {
        var range = Range.<Double>leftUnbounded(Range.Bound.inclusive(maxScore));
        List<Object> results = redis.executePipelined((RedisCallback<Object>) connection -> {
            for (int i = 0; i < keys.size(); i++) {
                zRevRange(connection, keys.get(i), range, offsets[i], count);
            }
            return null;
        });
        List<List<TimelineEntry>> pages = new ArrayList<>(keys.size());
        for (Object result : results) {
            pages.add(entries((Collection<?>) result));
        }
        return pages;
    }

    private static void zRevRange(RedisConnection connection, String key, Range<Double> range, long offset, int count) {
        connection.zSetCommands().zRevRangeByScoreWithScores(key.getBytes(StandardCharsets.UTF_8), range,
                Limit.limit().offset(Math.toIntExact(offset)).count(count));
    }

    private static List<TimelineEntry> entries(Collection<?> tuples) {
        if (tuples == null) {
            return List.of();
        }
        List<TimelineEntry> entries = new ArrayList<>(tuples.size());
        for (Object tuple : tuples) {
            String member;
            double score;
            if (tuple instanceof TypedTuple<?> typed) {
                member = String.valueOf(typed.getValue());
                score = typed.getScore();
            } else {
                var raw = (Tuple) tuple;
                member = new String(raw.getValue(), StandardCharsets.UTF_8);
                score = raw.getScore();
            }
            entries.add(new TimelineEntry(Long.parseLong(member), (long) score));
        }
        return entries;
    }

    static String inbox(long userId) {
        return RedisKeys.inbox(userId);
    }

    static String outbox(long authorId) {
        return RedisKeys.outbox(authorId);
    }
}
