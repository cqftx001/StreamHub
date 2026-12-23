package com.streamhub.worker.heat;

import com.streamhub.common.redis.RedisKeys;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;

/** Publish absolute scores. Retrying a batch never increments a video twice. */
@Component
class HotScores {
    private static final int CAPACITY = 1000;
    private static final DefaultRedisScript<Long> WRITE = new DefaultRedisScript<>("""
            if ARGV[1] == 'replace' then redis.call('DEL', KEYS[1]) end
            for i = 2, #ARGV, 2 do
                if tonumber(ARGV[i+1]) > 0 then
                    redis.call('ZADD', KEYS[1], ARGV[i+1], ARGV[i])
                else
                    redis.call('ZREM', KEYS[1], ARGV[i])
                end
            end
            return redis.call('ZCARD', KEYS[1])
            """, Long.class);

    private final StringRedisTemplate redis;

    HotScores(StringRedisTemplate redis) {
        this.redis = redis;
    }

    /** Keep older popular videos in contention. Only the new-pool side has a 48-hour cutoff. */
    List<Long> candidates(Instant now) {
        var groups = redis.executePipelined((RedisCallback<Object>) connection -> {
            var zset = connection.zSetCommands();
            zset.zRange(RedisKeys.hotRank().getBytes(StandardCharsets.UTF_8), 0, -1);
            zset.zRangeByScore(RedisKeys.newPool().getBytes(StandardCharsets.UTF_8),
                    now.minus(NewVideoPool.WINDOW).toEpochMilli(), now.toEpochMilli());
            return null;
        });
        var ids = new LinkedHashSet<Long>();
        for (Object group : groups) {
            for (Object member : (Collection<?>) group) {
                ids.add(Long.valueOf((String) member));
            }
        }
        return List.copyOf(ids);
    }

    void update(Map<Long, Double> scores) {
        if (!scores.isEmpty()) {
            write("update", scores.entrySet().stream().toList());
        }
    }

    // A single-key script prevents readers from seeing a partially rebuilt ranking.
    void replace(Map<Long, Double> scores) {
        write("replace", scores.entrySet().stream()
                .filter(entry -> entry.getValue() > 0)
                .sorted(Map.Entry.<Long, Double>comparingByValue().thenComparing(Map.Entry::getKey).reversed())
                .limit(CAPACITY).toList());
    }

    private void write(String mode, List<Map.Entry<Long, Double>> entries) {
        var args = new ArrayList<String>(1 + 2 * entries.size());
        args.add(mode);
        for (var entry : entries) {
            if (!Double.isFinite(entry.getValue())) {
                throw new IllegalArgumentException("Invalid heat score");
            }
            args.add(entry.getKey().toString());
            args.add(entry.getValue().toString());
        }
        redis.execute(WRITE, List.of(RedisKeys.hotRank()), args.toArray());
        // A rebuild or a delayed like can race the independent video.deleted consumer. If deletion
        // happens after this check the listener itself removes the member.
        if (entries.isEmpty()) {
            return;
        }
        List<Object> deleted = redis.executePipelined((RedisCallback<Object>) connection -> {
            for (var entry : entries) {
                String key = RedisKeys.feedDeleted(entry.getKey());
                connection.keyCommands().exists(key.getBytes(StandardCharsets.UTF_8));
            }
            return null;
        });
        var removed = new ArrayList<String>();
        for (int i = 0; i < entries.size(); i++) {
            Object value = deleted.get(i);
            if (Boolean.TRUE.equals(value) || (value instanceof Number n && n.longValue() > 0)) {
                removed.add(entries.get(i).getKey().toString());
            }
        }
        if (!removed.isEmpty()) {
            redis.opsForZSet().remove(RedisKeys.hotRank(), removed.toArray());
        }
    }
}
