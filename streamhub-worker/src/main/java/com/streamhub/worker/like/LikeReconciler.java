package com.streamhub.worker.like;

import com.streamhub.common.event.LikeChanged;
import com.streamhub.common.redis.RedisKeys;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.connection.RedisClusterConnection;
import org.springframework.data.redis.connection.ReturnType;
import org.springframework.data.redis.core.Cursor;
import org.springframework.data.redis.core.RedisCallback;
import org.springframework.data.redis.core.ScanOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

import static java.nio.charset.StandardCharsets.UTF_8;

@Component
public class LikeReconciler {
    private static final Logger log = LoggerFactory.getLogger(LikeReconciler.class);
    private static final long RETENTION = Duration.ofDays(7).toMillis();
    private static final byte[] SNAPSHOT = """
            if redis.call('PTTL', KEYS[1]) > tonumber(ARGV[1]) then return {'busy'} end
            return redis.call('SMEMBERS', KEYS[1])
            """.getBytes(UTF_8);
    // A concurrent API mutation extends TTL beyond retention. Never overwrite that change.
    private static final RedisScript<Long> RESTORE = RedisScript.of("""
            if redis.call('PTTL', KEYS[1]) > tonumber(ARGV[1]) then return 0 end
            redis.call('DEL', KEYS[1])
            redis.call('SADD', KEYS[1], '0')
            for i = 2, #ARGV, 1000 do
                redis.call('SADD', KEYS[1], unpack(ARGV, i, math.min(i + 999, #ARGV)))
            end
            redis.call('PEXPIRE', KEYS[1], ARGV[1])
            return 1
            """, Long.class);

    private final StringRedisTemplate redis;
    private final LikeAuditMapper audit;
    private final LikeWriteMapper mapper;
    private final LikeWriteService writes;
    private final LikeSlots slots;
    private final TransactionTemplate transactions;
    private final Duration quiet;

    public LikeReconciler(StringRedisTemplate redis, LikeAuditMapper audit, LikeWriteMapper mapper,
                          LikeWriteService writes, LikeSlots slots, TransactionTemplate transactions,
                          @Value("${streamhub.likes.quiet-minutes:5}") int minutes) {
        this.redis = redis;
        this.audit = audit;
        this.mapper = mapper;
        this.writes = writes;
        this.slots = slots;
        this.transactions = transactions;
        this.quiet = Duration.ofMinutes(minutes);
    }

    @Scheduled(fixedDelayString = "${streamhub.likes.audit-delay-ms:3600000}", initialDelay = 60000)
    public void reconcile() {
        if (!mapper.ready()) {
            return;
        }
        slots.refresh();
        var cutoff = Instant.now().minus(quiet);
        var deferred = new HashMap<String, Instant>();
        for (long video : candidates()) {
            try {
                if (reconcileVideo(video, cutoff)) {
                    continue;
                }
            } catch (RuntimeException failure) {
                log.warn("Like reconciliation deferred for video {}", video, failure);
            }
            for (String key : RedisKeys.likeSets(video)) {
                var moved = slots.changedAt(key);
                if (moved != null) {
                    deferred.put(key, moved);
                }
            }
        }
        slots.complete(cutoff, deferred);
    }

    // Include Redis-only writes (process death before Kafka or compensation) as well as recently
    // persisted videos whose sets might have disappeared in a failover.
    private Set<Long> candidates() {
        Set<Long> result = new HashSet<>();
        long after = 0;
        List<Long> page;
        do {
            page = audit.recent(after);
            result.addAll(page);
            if (!page.isEmpty()) {
                after = page.getLast();
            }
        } while (page.size() == 500);
        String pattern = RedisKeys.likeSet(0, 0).replace("0:0", "*");
        var scan = ScanOptions.scanOptions().match(pattern).count(500).build();
        redis.execute((RedisCallback<Void>) connection -> {
            if (connection instanceof RedisClusterConnection cluster) {
                for (var node : cluster.clusterGetNodes()) {
                    if (node.isMaster()) {
                        collect(cluster.scan(node, scan), result);
                    }
                }
            } else {
                collect(connection.keyCommands().scan(scan), result);
            }
            return null;
        }, true);
        return result;
    }

    private static void collect(Cursor<byte[]> cursor, Set<Long> videos) {
        try (cursor) {
            while (cursor.hasNext()) {
                String key = new String(cursor.next(), UTF_8);
                int from = key.indexOf('{') + 1;
                int end = key.lastIndexOf(':');
                if (end > from) {
                    try {
                        videos.add(Long.parseLong(key, from, end, 10));
                    } catch (NumberFormatException malformed) {
                        log.warn("Ignoring malformed like shard while scanning Redis");
                    }
                }
            }
        }
    }

    boolean reconcileVideo(long video, Instant cutoff) {
        if (audit.busy(video, quiet.toSeconds())) {
            return false;
        }
        var keys = RedisKeys.likeSets(video);
        var snapshots = redis.executePipelined((RedisCallback<Object>) connection -> {
            for (String key : keys) {
                connection.scriptingCommands().eval(SNAPSHOT, ReturnType.MULTI, 1,
                        key.getBytes(UTF_8), Long.toString(RETENTION).getBytes(UTF_8));
            }
            return null;
        });
        for (var snapshot : snapshots) {
            if (((List<?>) snapshot).contains("busy")) {
                return false;
            }
        }
        return Boolean.TRUE.equals(transactions.execute(tx -> {
            var byShard = new HashMap<Integer, Set<Long>>();
            for (long user : audit.lockActive(video)) {
                byShard.computeIfAbsent(RedisKeys.likeShard(user), ignored -> new HashSet<>()).add(user);
            }
            if (audit.busy(video, quiet.toSeconds())) {
                return false;
            }
            var repairs = new ArrayList<LikeChanged>();
            for (int shard = 0; shard < keys.size(); shard++) {
                String key = keys.get(shard);
                var values = (List<?>) snapshots.get(shard);
                var changed = slots.changedAt(key);
                if (changed != null && !changed.isBefore(cutoff)) {
                    return false;
                }
                if (values.isEmpty() && changed == null) {
                    continue; // ordinary expiry is not an unlike
                }
                var actual = new HashSet<Long>();
                for (var value : values) {
                    if (!"0".equals(value)) {
                        actual.add(Long.parseLong(value.toString()));
                    }
                }
                var expected = byShard.getOrDefault(shard, Set.of());
                if (actual.equals(expected)) {
                    continue;
                }
                if (changed != null) {
                    var args = new ArrayList<String>();
                    args.add(Long.toString(RETENTION));
                    expected.forEach(id -> args.add(id.toString()));
                    if (redis.execute(RESTORE, List.of(key), args.toArray()) != 1L) {
                        return false;
                    }
                } else {
                    for (long user : actual) {
                        if (!expected.contains(user)) {
                            repairs.add(LikeChanged.like(video, user, cutoff));
                        }
                    }
                    for (long user : expected) {
                        if (!actual.contains(user)) {
                            repairs.add(LikeChanged.unlike(video, user, cutoff));
                        }
                    }
                }
            }
            writes.persist(repairs);
            audit.correct(video);
            return true;
        }));
    }
}
