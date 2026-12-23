package com.streamhub.interaction.service;

import com.streamhub.common.event.LikeChanged;
import com.streamhub.common.redis.RedisKeys;
import com.streamhub.interaction.error.InteractionErrorCode;
import com.streamhub.interaction.error.InteractionException;
import com.streamhub.interaction.mapper.LikeMapper;
import com.streamhub.interaction.mapper.LikeMapper.Shard;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.ReturnType;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

import static java.nio.charset.StandardCharsets.UTF_8;

@Component
public class LikeSets {
    // A read guarantees at least seven days of retention. Only a real mutation adds the quiet
    // window on top. PTTL > seven days tells the worker to leave even a busy, read-only shard alone
    // until that window ends. GT prevents reads from shortening it.
    private static final long RETENTION = Duration.ofDays(7).toSeconds();
    private static final RedisScript<Long> CHANGE = RedisScript.of("""
            if redis.call('EXISTS', KEYS[1]) == 0 then return -1 end
            local changed = redis.call(ARGV[1], KEYS[1], ARGV[2])
            if changed == 0 then
                redis.call('EXPIRE', KEYS[1], ARGV[3], 'GT')
                return 0
            end
            redis.call('EXPIRE', KEYS[1], ARGV[4])
            local now = redis.call('TIME')
            return now[1] * 1000000 + now[2]
            """, Long.class);
    private static final byte[] COUNT = """
            local n = redis.call('SCARD', KEYS[1])
            if n == 0 then return -1 end
            redis.call('EXPIRE', KEYS[1], ARGV[1], 'GT')
            return n - 1
            """.getBytes(UTF_8);
    private static final byte[] FILL = """
            if redis.call('EXISTS', KEYS[1]) == 0 then
                redis.call('SADD', KEYS[1], '0')
                for i = 2, #ARGV, 1000 do
                    redis.call('SADD', KEYS[1], unpack(ARGV, i, math.min(i + 999, #ARGV)))
                end
                redis.call('EXPIRE', KEYS[1], ARGV[1])
            end
            return redis.call('SCARD', KEYS[1]) - 1
            """.getBytes(UTF_8);

    private final StringRedisTemplate redis;
    private final LikeMapper mapper;
    private final long writeTtl;

    public LikeSets(StringRedisTemplate redis, LikeMapper mapper,
                    @Value("${streamhub.likes.quiet-minutes:5}") int quietMinutes) {
        this.redis = redis;
        this.mapper = mapper;
        this.writeTtl = RETENTION + Duration.ofMinutes(quietMinutes).toSeconds();
    }

    public Optional<LikeChanged> change(long video, long user, boolean like) {
        String key = RedisKeys.likeSetFor(video, user);
        for (int attempt = 0; attempt < 3; attempt++) {
            long micros = redis.execute(CHANGE, List.of(key), like ? "SADD" : "SREM", Long.toString(user),
                    Long.toString(RETENTION), Long.toString(writeTtl));
            if (micros == 0) {
                return Optional.empty();
            }
            if (micros > 0) {
                var at = Instant.ofEpochSecond(micros / 1_000_000, micros % 1_000_000 * 1000);
                return Optional.of(like ? LikeChanged.like(video, user, at) : LikeChanged.unlike(video, user, at));
            }
            fill(List.of(new Shard(video, RedisKeys.likeShard(user))));
        }
        throw new InteractionException(InteractionErrorCode.UNAVAILABLE);
    }

    public Map<Long, Long> counts(List<Long> videos) {
        var shards = new ArrayList<Shard>();
        for (long video : videos) {
            for (int index = 0; index < RedisKeys.LIKE_SHARDS; index++) {
                shards.add(new Shard(video, index));
            }
        }
        var counts = redis.executePipelined((RedisCallback<Object>) connection -> {
            for (Shard shard : shards) {
                connection.scriptingCommands().eval(COUNT, ReturnType.INTEGER, 1, key(shard), bytes(RETENTION));
            }
            return null;
        });
        var result = new HashMap<Long, Long>();
        var missing = new ArrayList<Shard>();
        for (int i = 0; i < shards.size(); i++) {
            long count = (Long) counts.get(i);
            if (count < 0) {
                missing.add(shards.get(i));
            } else {
                result.merge(shards.get(i).videoId(), count, Long::sum);
            }
        }
        if (!missing.isEmpty()) {
            var filled = fill(missing);
            for (int i = 0; i < missing.size(); i++) {
                result.merge(missing.get(i).videoId(), (Long) filled.get(i), Long::sum);
            }
        }
        return result;
    }

    private List<Object> fill(List<Shard> shards) {
        Map<Shard, List<byte[]>> byShard = new HashMap<>();
        for (var shard : shards) {
            var args = new ArrayList<byte[]>();
            args.add(key(shard));
            args.add(bytes(RETENTION));
            byShard.put(shard, args);
        }
        for (var user : mapper.likedUsers(shards)) {
            byShard.get(new Shard(user.videoId(), user.shard())).add(bytes(user.userId()));
        }
        return redis.executePipelined((RedisCallback<Object>) connection -> {
            for (var shard : shards) {
                connection.scriptingCommands().eval(FILL, ReturnType.INTEGER, 1, byShard.get(shard).toArray(byte[][]::new));
            }
            return null;
        });
    }

    private static byte[] key(Shard shard) {
        return RedisKeys.likeSet(shard.videoId(), shard.index()).getBytes(UTF_8);
    }

    private static byte[] bytes(long value) {
        return Long.toString(value).getBytes(UTF_8);
    }
}
