package com.streamhub.video.cache;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.streamhub.common.redis.RedisKeys;
import com.streamhub.video.cache.VideoCacheStore.Entry;
import com.streamhub.video.entity.VideoMetadata;
import com.streamhub.video.mapper.VideoDetailMapper;
import com.streamhub.video.service.VideoEditService;
import jakarta.annotation.PreDestroy;
import org.redisson.api.RLock;
import org.redisson.api.RTopic;
import org.redisson.api.RedissonClient;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.function.Function;
import java.util.stream.Collectors;

@Component
public class VideoCache {
    private static final Logger log = LoggerFactory.getLogger(VideoCache.class);
    private final Cache<String, Entry> local = Caffeine.newBuilder().maximumSize(20_000)
            .expireAfterWrite(Duration.ofSeconds(15)).build();
    private final ThreadPoolExecutor refreshers = new ThreadPoolExecutor(4, 4, 30, TimeUnit.SECONDS,
            new ArrayBlockingQueue<>(256), Thread.ofPlatform().name("video-refresh-", 0).factory());
    private final ScheduledExecutorService delayed = Executors.newScheduledThreadPool(2,
            Thread.ofPlatform().name("video-evict-", 0).factory());
    private final Set<Long> refreshing = ConcurrentHashMap.newKeySet();
    private final VideoBloom bloom;
    private final VideoCacheStore store;
    private final VideoDetailMapper mapper;
    private final RTopic invalidations;
    private final int listener;

    public VideoCache(VideoBloom bloom, VideoCacheStore store, VideoDetailMapper mapper, RedissonClient redis) {
        this.bloom = bloom;
        this.store = store;
        this.mapper = mapper;
        this.invalidations = redis.getTopic("cache:invalidate");
        this.listener = invalidations.addListener(String.class, (channel, key) -> local.invalidate(key));
    }

    @PreDestroy
    public void close() {
        invalidations.removeListener(listener);
        refreshers.shutdownNow();
        delayed.shutdownNow();
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void changed(VideoEditService.Changed event) {
        invalidate(event.id(), 0);
    }

    private void invalidate(long id, int attempt) {
        String key = RedisKeys.videoDetail(id);
        local.invalidate(key);
        try {
            // Serialize deletion against a cold reader or hot refresh already loading the old row.
            var lock = store.lock(id);
            lock.lock();
            try {
                store.delete(id);
                invalidations.publish(key);
            } finally {
                lock.unlock();
            }
        } catch (RuntimeException failure) {
            log.warn("Video cache invalidation failed for {} on attempt {}", id, attempt + 1, failure);
            if (attempt < 4) {
                delayed.schedule(() -> invalidate(id, attempt + 1), 500L << attempt, TimeUnit.MILLISECONDS);
            }
            return;
        }
        if (attempt == 0) {
            delayed.schedule(() -> invalidate(id, 1), 500, TimeUnit.MILLISECONDS);
        }
    }

    public Map<Long, VideoMetadata> find(Collection<Long> ids) {
        Map<Long, VideoMetadata> result = new HashMap<>();
        var candidates = ids.stream().distinct().filter(id -> id > 0).toList();
        for (int start = 0; start < candidates.size(); start += 100) {
            findBatch(candidates.subList(start, Math.min(start + 100, candidates.size())), result);
        }
        return result;
    }

    private void findBatch(List<Long> ids, Map<Long, VideoMetadata> result) {
        List<Long> misses = new ArrayList<>();
        for (long id : bloom.candidates(ids)) {
            var entry = local.getIfPresent(RedisKeys.videoDetail(id));
            if (entry == null) {
                misses.add(id);
            } else {
                if (entry.expired()) {
                    scheduleRefresh(id);
                }
                result.put(id, entry.video());
            }
        }
        var cached = store.read(misses);
        cached.forEach((id, entry) -> accept(id, entry, result));
        misses.removeAll(cached.keySet());
        if (!misses.isEmpty()) {
            loadMissing(misses, result);
        }
    }

    // Never wait while holding another video's lock. Batch the uncontended cold reads into one SQL.
    private void loadMissing(List<Long> ids, Map<Long, VideoMetadata> result) {
        List<Long> owned = new ArrayList<>();
        List<RLock> locks = new ArrayList<>();
        List<Long> contested = new ArrayList<>();
        try {
            for (long id : ids) {
                var lock = store.lock(id);
                if (lock.tryLock()) {
                    locks.add(lock);
                    owned.add(id);
                } else {
                    contested.add(id);
                }
            }
            if (!owned.isEmpty()) {
                loadLocked(owned, result);
            }
        } finally {
            // Submit every unlock even if one shard is down. Failed release of an earlier lock
            // must not strand locks on other shards under the Redisson watchdog.
            var releases = locks.stream().map(lock -> lock.unlockAsync().toCompletableFuture())
                    .toArray(CompletableFuture[]::new);
            CompletableFuture.allOf(releases).join();
        }
        for (long id : contested) {
            var lock = store.lock(id);
            lock.lock();
            try {
                loadLocked(List.of(id), result);
            } finally {
                lock.unlock();
            }
        }
    }

    private void loadLocked(List<Long> ids, Map<Long, VideoMetadata> result) {
        var cached = store.read(ids);
        cached.forEach((id, entry) -> accept(id, entry, result));
        var missing = ids.stream().filter(id -> !cached.containsKey(id)).toList();
        if (!missing.isEmpty()) {
            rebuild(missing).forEach((id, entry) -> accept(id, entry, result));
        }
    }

    private Map<Long, Entry> rebuild(List<Long> ids) {
        var rows = mapper.details(ids).stream().collect(Collectors.toMap(VideoMetadata::id, Function.identity()));
        return store.write(ids, rows);
    }

    private void accept(long id, Entry entry, Map<Long, VideoMetadata> result) {
        if (entry.video() == null) {
            return; // keep negative entries in Redis only
        }
        result.put(id, entry.video());
        if (entry.expired()) {
            scheduleRefresh(id);
        } else {
            local.put(RedisKeys.videoDetail(id), entry);
        }
    }

    private void scheduleRefresh(long id) {
        if (!refreshing.add(id)) {
            return;
        }
        try {
            refreshers.execute(() -> {
                try {
                    refresh(id);
                } catch (RuntimeException failure) {
                    log.warn("Video refresh failed for {}", id, failure);
                } finally {
                    refreshing.remove(id);
                }
            });
        } catch (RejectedExecutionException full) {
            refreshing.remove(id); // the next stale read can try again
        }
    }

    private void refresh(long id) {
        var lock = store.lock(id);
        if (!lock.tryLock()) {
            return;
        }
        try {
            var ids = List.of(id);
            var latest = store.read(ids).get(id);
            if (latest != null && latest.expired()) {
                rebuild(ids);
                invalidations.publish(RedisKeys.videoDetail(id));
            }
            local.invalidate(RedisKeys.videoDetail(id));
        } finally {
            lock.unlock();
        }
    }
}
