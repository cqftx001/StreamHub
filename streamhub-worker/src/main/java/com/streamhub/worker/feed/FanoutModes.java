package com.streamhub.worker.feed;

import com.streamhub.common.port.FanoutMode;
import com.streamhub.common.port.FollowQuery;
import com.streamhub.common.redis.RedisKeys;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

/**
 * Cached fan-out mode ({@code fanout_mode:{authorId}}, C2: the mode is persisted in MySQL and only cached
 * here, never recomputed from the follower count).
 *
 * <p>Because the mode only moves PUSH → PULL (C1), PULL is written unconditionally and forever, while PUSH
 * is only ever added with SET NX and a TTL. A reader that loaded PUSH from MySQL just before the upgrade
 * therefore cannot overwrite the PULL that the upgrade wrote after it.
 */
@Component
class FanoutModes {
    private final StringRedisTemplate redis;
    private final FollowQuery follows;
    private final FeedProperties properties;

    FanoutModes(StringRedisTemplate redis, FollowQuery follows, FeedProperties properties) {
        this.redis = redis;
        this.follows = follows;
        this.properties = properties;
    }

    FanoutMode get(long authorId) {
        String key = RedisKeys.fanoutMode(authorId);
        String cached = redis.opsForValue().get(key);
        if (cached != null) {
            return FanoutMode.valueOf(cached);
        }
        FanoutMode stored = follows.fanoutMode(authorId);
        if (stored == FanoutMode.PULL) {
            markPull(authorId);
        } else {
            redis.opsForValue().setIfAbsent(key, FanoutMode.PUSH.name(), properties.pushModeTtl());
        }
        return stored;
    }

    void markPull(long authorId) {
        redis.opsForValue().set(RedisKeys.fanoutMode(authorId), FanoutMode.PULL.name());
    }
}
