package com.streamhub.worker.like;

import com.streamhub.common.event.LikeChanged;
import com.streamhub.common.redis.RedisKeys;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.TreeMap;

@Service
public class LikeWriteService {
    private final LikeWriteMapper mapper;

    public LikeWriteService(LikeWriteMapper mapper) {
        this.mapper = mapper;
    }

    record Relation(long video, long user) {
    }

    public record Change(long videoId, long userId, int shard, int status, Instant at) {
        static Change from(LikeChanged event) {
            return new Change(event.videoId(), event.userId(), RedisKeys.likeShard(event.userId()),
                    event.delta() > 0 ? 1 : 0, event.occurredAt());
        }
    }

    @Transactional
    public void persist(List<LikeChanged> events) {
        if (events.isEmpty()) {
            return;
        }
        // A delayed compensation can arrive after its inverse. Keep the last Redis mutation for
        // each relation, including an unlike for which the original like has not arrived yet.
        var latest = new LinkedHashMap<Relation, Change>();
        for (var event : events) {
            latest.merge(new Relation(event.videoId(), event.userId()), Change.from(event),
                    (a, b) -> a.at().isAfter(b.at()) ? a : b);
        }
        var changes = List.copyOf(latest.values());
        mapper.seed(changes);
        var deltas = new TreeMap<Long, Long>();
        for (var change : changes) {
            if (mapper.apply(change) == 2) {
                deltas.merge(change.videoId(), change.status() == 1 ? 1L : -1L, Long::sum);
            }
        }
        mapper.advance(changes);
        deltas.forEach(mapper::increment);
    }
}
