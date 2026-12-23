package com.streamhub.video.cache;

import com.streamhub.common.redis.RedisKeys;
import com.streamhub.video.entity.Video;
import com.streamhub.video.mapper.VideoDetailMapper;
import jakarta.annotation.PostConstruct;
import org.redisson.api.RBloomFilter;
import org.redisson.api.RedissonClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.util.Collection;
import java.util.List;

@Component
public class VideoBloom {
    private final RBloomFilter<Long> filter;
    private final VideoDetailMapper mapper;

    public VideoBloom(RedissonClient redis, VideoDetailMapper mapper) {
        this.filter = redis.getBloomFilter(RedisKeys.videoBloom());
        this.mapper = mapper;
    }

    @PostConstruct
    public void populate() {
        filter.tryInit(10_000_000, 0.001);
        long after = 0;
        List<Long> ids;
        do {
            ids = mapper.idsAfter(after);
            if (!ids.isEmpty()) {
                filter.add(ids);
                after = ids.getLast();
            }
        } while (ids.size() == 1000);
        filter.add(0L); // positive ids only, sentinel also detects eviction of the bitset
    }

    @Scheduled(fixedDelay = 60000, initialDelay = 60000)
    public void recover() {
        if (!filter.isExists() || !filter.contains(0L)) {
            populate();
        }
    }

    // Insert before commit so that a just-published video is never blocked by a stale filter.
    // A transaction rollback can only cause a harmless false positive.
    @TransactionalEventListener(phase = TransactionPhase.BEFORE_COMMIT)
    public void register(Video video) {
        filter.add(video.id());
    }

    public List<Long> candidates(Collection<Long> ids) {
        var checks = ids.stream()
                .map(id -> filter.containsAsync(id).thenApply(found -> found ? id : null)).toList();
        return checks.stream().map(check -> check.toCompletableFuture().join())
                .filter(java.util.Objects::nonNull).toList();
    }
}
