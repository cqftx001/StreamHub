package com.streamhub.video.cache;

import com.streamhub.common.redis.RedisKeys;
import com.streamhub.video.entity.VideoMetadata;
import org.redisson.api.RLock;
import org.redisson.api.RScript;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ThreadLocalRandom;

/** The map entry lock is owned by Redisson. The hash itself and its TTL are written atomically. */
@Component
public class VideoCacheStore {
    private static final String FIELD = "detail";
    private static final String WRITE = """
            redis.call('HSET', KEYS[1], ARGV[1], ARGV[2])
            return redis.call('EXPIRE', KEYS[1], ARGV[3])
            """;
    private final JsonMapper json = JsonMapper.builder().build();
    private final RedissonClient redis;

    public VideoCacheStore(RedissonClient redis) {
        this.redis = redis;
    }

    public void delete(long id) {
        redis.getMap(RedisKeys.videoDetail(id)).delete();
    }

    public RLock lock(long id) {
        return redis.getMap(RedisKeys.videoDetail(id)).getLock(FIELD);
    }

    public Map<Long, Entry> read(List<Long> ids) {
        Map<Long, Entry> entries = new HashMap<>();
        if (ids.isEmpty()) {
            return entries;
        }
        // Redisson pipelines individual HGETs to their owning nodes, never a cross-slot MGET.
        var batch = redis.createBatch();
        ids.forEach(id -> batch.getMap(RedisKeys.videoDetail(id)).getAsync(FIELD));
        var values = batch.execute().getResponses();
        for (int i = 0; i < ids.size(); i++) {
            if (values.get(i) instanceof String value) {
                entries.put(ids.get(i), json.readValue(value, Entry.class));
            }
        }
        return entries;
    }

    public Map<Long, Entry> write(List<Long> ids, Map<Long, VideoMetadata> rows) {
        var entries = new HashMap<Long, Entry>();
        var batch = redis.createBatch();
        var ranks = redis.<String>getScoredSortedSet(RedisKeys.hotRank())
                .revRank(ids.stream().map(String::valueOf).toList());
        for (int i = 0; i < ids.size(); i++) {
            long id = ids.get(i);
            VideoMetadata row = rows.get(id);
            if (row != null && row.publishedAt() == null) {
                continue;
            }
            boolean hot = row != null && ranks.get(i) != null && ranks.get(i) < 1000;
            long ttl = row == null ? 60 : 1800 + ThreadLocalRandom.current().nextInt(301);
            var entry = new Entry(row, hot ? System.currentTimeMillis() + 60_000 : Long.MAX_VALUE);
            entries.put(id, entry);
            batch.getScript().evalAsync(RScript.Mode.READ_WRITE, WRITE, RScript.ReturnType.LONG,
                    List.of(RedisKeys.videoDetail(id)), FIELD, json.writeValueAsString(entry), Long.toString(ttl));
        }
        if (!entries.isEmpty()) {
            batch.execute();
        }
        return entries;
    }

    public record Entry(VideoMetadata video, long refreshAt) {
        boolean expired() {
            return refreshAt <= System.currentTimeMillis();
        }
    }
}
