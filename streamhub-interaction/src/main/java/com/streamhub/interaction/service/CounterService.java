package com.streamhub.interaction.service;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.streamhub.common.event.LikeChanged;
import com.streamhub.common.port.VideoCounterQuery;
import com.streamhub.common.port.VideoCounters;
import com.streamhub.interaction.mapper.LikeMapper;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Duration;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class CounterService implements VideoCounterQuery {
    private final Cache<Long, VideoCounters> cache = Caffeine.newBuilder().maximumSize(20_000)
            .expireAfterWrite(Duration.ofSeconds(1)).build();
    private final LikeSets likes;
    private final LikeMapper mapper;

    public CounterService(LikeSets likes, LikeMapper mapper) {
        this.likes = likes;
        this.mapper = mapper;
    }

    @EventListener
    public void invalidate(LikeChanged event) {
        cache.invalidate(event.videoId());
    }

    // An event, not a direct call: tests may replace this bean with a VideoCounterQuery mock.
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void invalidate(CountChanges.Changed change) {
        cache.invalidate(change.videoId());
    }

    @Override
    public Map<Long, VideoCounters> findCounters(Collection<Long> videoIds) {
        return cache.getAll(videoIds, missing -> {
            List<Long> ids = List.copyOf(missing);
            var result = new HashMap<Long, VideoCounters>();
            for (int start = 0; start < ids.size(); start += 32) {
                var batch = ids.subList(start, Math.min(start + 32, ids.size()));
                var counts = likes.counts(batch);
                for (var row : mapper.counters(batch)) {
                    result.put(row.videoId(), row);
                }
                for (long id : batch) {
                    var row = result.getOrDefault(id, VideoCounters.zero(id));
                    result.put(id, new VideoCounters(id, counts.get(id), row.commentCount(),
                            row.favoriteCount(), row.playCount()));
                }
            }
            return result;
        });
    }
}
