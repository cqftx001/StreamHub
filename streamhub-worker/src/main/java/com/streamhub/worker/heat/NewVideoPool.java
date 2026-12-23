package com.streamhub.worker.heat;

import com.streamhub.common.event.KafkaTopics;
import com.streamhub.common.event.VideoDeleted;
import com.streamhub.common.event.VideoPublished;
import com.streamhub.common.redis.RedisKeys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;

@Component
class NewVideoPool {
    static final Duration WINDOW = Duration.ofHours(48);
    private final StringRedisTemplate redis;
    private final Duration deletedTtl;

    NewVideoPool(StringRedisTemplate redis,
                 @Value("${streamhub.feed.deleted-ttl:7d}") Duration deletedTtl) {
        this.deletedTtl = deletedTtl;
        this.redis = redis;
    }

    @KafkaListener(id = "heat-new", groupId = "streamhub-heat-new", topics = KafkaTopics.VIDEO_PUBLISHED)
    void published(VideoPublished event, Acknowledgment ack) {
        String member = Long.toString(event.videoId());
        String key = RedisKeys.newPool();
        if (event.occurredAt().isAfter(Instant.now().minus(WINDOW))) {
            redis.opsForZSet().add(key, member, event.occurredAt().toEpochMilli());
            // Also clean up a late publish on replay.
            if (Boolean.TRUE.equals(redis.hasKey(RedisKeys.feedDeleted(event.videoId())))) {
                redis.opsForZSet().remove(key, member);
            }
        }
        removeExpired();
        ack.acknowledge();
    }

    @KafkaListener(id = "heat-delete", groupId = "streamhub-heat-delete", topics = KafkaTopics.VIDEO_DELETED)
    void deleted(VideoDeleted event, Acknowledgment ack) {
        String member = Long.toString(event.videoId());
        // This group can see a delete before the following-feed group. Share its marker without
        // shortening its lifetime. A publish arriving later will remove its own write.
        redis.opsForValue().setIfAbsent(RedisKeys.feedDeleted(event.videoId()), "1", deletedTtl);
        redis.opsForZSet().remove(RedisKeys.newPool(), member);
        redis.opsForZSet().remove(RedisKeys.hotRank(), member);
        ack.acknowledge();
    }

    @Scheduled(fixedRate = 300_000)
    void removeExpired() {
        redis.opsForZSet().removeRangeByScore(RedisKeys.newPool(), Double.NEGATIVE_INFINITY,
                Instant.now().minus(WINDOW).toEpochMilli());
    }
}
