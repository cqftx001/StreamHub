package com.streamhub.worker.feed;

import com.streamhub.common.redis.RedisKeys;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.connection.ReturnType;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations.TypedTuple;
import org.springframework.stereotype.Component;

import java.nio.charset.StandardCharsets;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

/**
 * Redis side of flow ①. Members are decimal video ids and scores are publish times in epoch milliseconds,
 * the convention the author profile page already reads. Every command touches one key, so pipelines are safe
 * on Redis Cluster (each command is routed to the node that owns its key, C6).
 */
@Component
class FeedTimelines {
    private final StringRedisTemplate redis;
    private final FeedProperties properties;

    FeedTimelines(StringRedisTemplate redis, FeedProperties properties) {
        this.redis = redis;
        this.properties = properties;
    }

    /** ZADD only; the caller trims with {@link #trimOutbox} once the write is confirmed (not deleted). */
    void addToOutbox(long authorId, long videoId, long publishedAtMillis) {
        redis.opsForZSet().add(RedisKeys.outbox(authorId), Long.toString(videoId), publishedAtMillis);
    }

    void trimOutbox(long authorId) {
        byte[] key = bytes(RedisKeys.outbox(authorId));
        redis.execute((RedisCallback<Object>) connection -> {
            trim(connection, key, properties.outboxSize());
            return null;
        });
    }

    void markDeleted(long videoId) {
        redis.opsForValue().set(RedisKeys.feedDeleted(videoId), "1", properties.deletedTtl());
    }

    boolean isDeleted(long videoId) {
        return Boolean.TRUE.equals(redis.hasKey(RedisKeys.feedDeleted(videoId)));
    }

    void removeFromOutbox(long authorId, long videoId) {
        redis.opsForZSet().remove(RedisKeys.outbox(authorId), Long.toString(videoId));
    }

    /**
     * Newest {@code count} live works of an author, for a follow back-fill. A publish racing its own delete
     * can leave a deleted id in the outbox for a moment; such members are skipped (their tombstones are read
     * in one pipeline) and older works fill the gap, with their original scores, so the back-fill still
     * holds N live videos in feed order.
     */
    List<TypedTuple<String>> recentOutbox(long authorId, int count) {
        int want = count;
        while (true) {
            List<TypedTuple<String>> candidates = newestInOutbox(authorId, want);
            List<TypedTuple<String>> live = withoutDeleted(candidates);
            if (live.size() >= count || candidates.size() < want) {
                return live.size() > count ? live.subList(0, count) : live;
            }
            want += count - live.size();
        }
    }

    private List<TypedTuple<String>> withoutDeleted(List<TypedTuple<String>> entries) {
        if (entries.isEmpty()) {
            return entries;
        }
        List<Object> flags = redis.executePipelined((RedisCallback<Object>) connection -> {
            var keys = connection.keyCommands();
            for (var entry : entries) {
                keys.exists(bytes(RedisKeys.feedDeleted(Long.parseLong(entry.getValue()))));
            }
            return null;
        });
        List<TypedTuple<String>> live = new java.util.ArrayList<>(entries.size());
        for (int i = 0; i < entries.size(); i++) {
            Object flag = flags.get(i);
            boolean deleted = flag instanceof Boolean b ? b : flag instanceof Number n && n.longValue() > 0;
            if (!deleted) {
                live.add(entries.get(i));
            }
        }
        return live;
    }

    /**
     * Newest {@code count} works of an author, newest first, in the feed's order (time desc, then numeric id
     * desc). Redis orders equal scores by member string, so "100" sorts below "81"; cutting by rank alone
     * could keep 81 and drop 100. The whole tie group at the boundary is read and the cut is made by number.
     */
    private List<TypedTuple<String>> newestInOutbox(long authorId, int count) {
        if (count == 0) {
            return List.of();
        }
        String key = RedisKeys.outbox(authorId);
        var ops = redis.opsForZSet();
        var last = ops.reverseRangeWithScores(key, count - 1L, count - 1L);
        Set<TypedTuple<String>> entries;
        if (last == null || last.isEmpty()) {
            entries = ops.reverseRangeWithScores(key, 0, -1);
        } else {
            double boundary = last.iterator().next().getScore();
            entries = ops.reverseRangeByScoreWithScores(key, boundary, Double.POSITIVE_INFINITY);
        }
        if (entries == null) {
            return List.of();
        }
        return entries.stream().sorted(FEED_ORDER).limit(count).toList();
    }

    /** Time desc, then numeric video id desc: the order the read side pages in. */
    static final Comparator<TypedTuple<String>> FEED_ORDER = Comparator
            .comparingDouble((TypedTuple<String> entry) -> entry.getScore()).reversed()
            .thenComparing(entry -> Long.parseLong(entry.getValue()), Comparator.reverseOrder());

    /** ZADD one video into each follower's inbox and trim each inbox, in one pipeline. */
    void pushToInboxes(Collection<Long> followerIds, long videoId, long publishedAtMillis) {
        byte[] member = bytes(Long.toString(videoId));
        redis.executePipelined((RedisCallback<Object>) connection -> {
            var zset = connection.zSetCommands();
            for (long follower : followerIds) {
                byte[] key = bytes(RedisKeys.inbox(follower));
                zset.zAdd(key, publishedAtMillis, member);
                trim(connection, key, properties.inboxSize());
            }
            return null;
        });
    }

    void addToInbox(long followerId, List<TypedTuple<String>> entries) {
        if (entries.isEmpty()) {
            return;
        }
        byte[] key = bytes(RedisKeys.inbox(followerId));
        redis.executePipelined((RedisCallback<Object>) connection -> {
            var zset = connection.zSetCommands();
            for (var entry : entries) {
                zset.zAdd(key, entry.getScore(), bytes(entry.getValue()));
            }
            trim(connection, key, properties.inboxSize());
            return null;
        });
    }

    /** SADD the author into each follower's pull list, in one pipeline. */
    void addPullFollow(Collection<Long> followerIds, long authorId) {
        byte[] member = bytes(Long.toString(authorId));
        redis.executePipelined((RedisCallback<Object>) connection -> {
            var sets = connection.setCommands();
            for (long follower : followerIds) {
                sets.sAdd(bytes(RedisKeys.pullFollow(follower)), member);
            }
            return null;
        });
    }

    void removePullFollow(long followerId, long authorId) {
        redis.opsForSet().remove(RedisKeys.pullFollow(followerId), Long.toString(authorId));
    }

    /** SREM the author from each follower's pull list, in one pipeline. */
    void removePullFollow(Collection<Long> followerIds, long authorId) {
        byte[] member = bytes(Long.toString(authorId));
        redis.executePipelined((RedisCallback<Object>) connection -> {
            var sets = connection.setCommands();
            for (long follower : followerIds) {
                sets.sRem(bytes(RedisKeys.pullFollow(follower)), member);
            }
            return null;
        });
    }

    /**
     * Keeps the newest {@code size} entries of one timeline in feed order. ZREMRANGEBYRANK alone would cut a
     * same-millisecond tie group by member string ("1000" sorts below "900"), so when the cut falls inside a
     * tie group the script drops the numerically smallest ids of that group instead. One key per call, so it
     * is safe on Redis Cluster; the common case (no excess, or no tie at the cut) is one or two commands.
     */
    private static final byte[] TRIM = bytes("""
            local excess = redis.call('ZCARD', KEYS[1]) - tonumber(ARGV[1])
            if excess <= 0 then return 0 end
            local cut = redis.call('ZRANGE', KEYS[1], excess - 1, excess, 'WITHSCORES')
            if cut[4] == nil or cut[4] ~= cut[2] then
              return redis.call('ZREMRANGEBYRANK', KEYS[1], 0, excess - 1)
            end
            local removed = redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', '(' .. cut[2])
            local group = redis.call('ZRANGEBYSCORE', KEYS[1], cut[2], cut[2])
            table.sort(group, function(a, b)
              if #a ~= #b then return #a < #b end
              return a < b
            end)
            for i = 1, excess - removed do redis.call('ZREM', KEYS[1], group[i]) end
            return excess
            """);

    private static void trim(RedisConnection connection, byte[] key, int size) {
        connection.scriptingCommands().eval(TRIM, ReturnType.INTEGER, 1, key, bytes(Integer.toString(size)));
    }

    private static byte[] bytes(String value) {
        return value.getBytes(StandardCharsets.UTF_8);
    }
}
