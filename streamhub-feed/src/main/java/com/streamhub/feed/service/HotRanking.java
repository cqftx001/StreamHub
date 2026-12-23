package com.streamhub.feed.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.streamhub.common.event.VideoDeleted;
import com.streamhub.common.port.VideoQuery;
import com.streamhub.common.port.VideoSummary;
import com.streamhub.common.redis.RedisKeys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

@Component
class HotRanking {
    private static final Logger log = LoggerFactory.getLogger(HotRanking.class);
    private final StringRedisTemplate redis;
    private final VideoQuery videos;

    // Card URLs are signed for 30 minutes. Keep the last successful snapshot for a shorter interval.
    private record Snapshot(List<Long> ids, List<VideoSummary> cards) {}
    private final Cache<String, Snapshot> snapshot = Caffeine.newBuilder().maximumSize(1)
            .expireAfterWrite(Duration.ofMinutes(25)).build();
    private final Cache<Long, Boolean> deleted = Caffeine.newBuilder().maximumSize(10_000)
            .expireAfterWrite(Duration.ofMinutes(30)).build();

    HotRanking(StringRedisTemplate redis, VideoQuery videos) {
        this.redis = redis;
        this.videos = videos;
    }

    List<Long> hot(int offset, int count) {
        return ids(redis.opsForZSet().reverseRange(RedisKeys.hotRank(), offset, offset + count - 1L));
    }

    List<Long> fresh(int count) {
        long cutoff = Instant.now().minus(Duration.ofHours(48)).toEpochMilli();
        return ids(redis.opsForZSet().reverseRangeByScore(RedisKeys.newPool(), cutoff,
                Double.POSITIVE_INFINITY, 0, count));
    }

    private List<Long> ids(Set<String> members) {
        return members == null ? List.of() : members.stream().map(Long::valueOf).toList();
    }

    List<VideoSummary> firstPage(List<Long> ids) {
        List<VideoSummary> page = new ArrayList<>();
        for (int i = 0; i < ids.size() && page.size() < 50; i += 50) {
            var batch = ids.subList(i, Math.min(i + 50, ids.size()));
            var visible = videos.findSummaries(batch);
            batch.stream().filter(visible::containsKey).map(visible::get).filter(VideoSummary::published)
                    .limit(50 - page.size()).forEach(page::add);
        }
        return List.copyOf(page);
    }

    @Scheduled(fixedRate = 60_000)
    void refresh() {
        try {
            var latest = hot(0, 1000);
            if (!latest.isEmpty()) {
                snapshot.put(RedisKeys.hotRank(), new Snapshot(latest, firstPage(latest)));
            }
        } catch (RuntimeException failure) {
            log.warn("Hot snapshot refresh failed, keeping previous ranking", failure);
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    void onDelete(VideoDeleted event) {
        deleted.put(event.videoId(), true);
    }

    List<Long> cached() {
        var value = snapshot.getIfPresent(RedisKeys.hotRank());
        return value == null ? List.of() : value.ids();
    }

    // No external calls here: the video metadata cache can depend on the same failed Redis cluster.
    List<VideoSummary> local(int count) {
        var value = snapshot.getIfPresent(RedisKeys.hotRank());
        return value == null ? List.of() : value.cards().stream()
                .filter(v -> deleted.getIfPresent(v.videoId()) == null).limit(count).toList();
    }
}
