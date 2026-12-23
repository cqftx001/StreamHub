package com.streamhub.feed.service;

import com.streamhub.common.redis.RedisKeys;
import org.redisson.api.RBloomFilter;
import org.redisson.api.RedissonClient;
import org.springframework.stereotype.Component;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

@Component
class DailyExposure {
    private final RedissonClient client;

    DailyExposure(RedissonClient client) {
        this.client = client;
    }

    Session open(long user) {
        var day = LocalDate.now(ZoneOffset.UTC);
        RBloomFilter<Long> filter = client.getBloomFilter(RedisKeys.exposure(user, day));
        boolean created = filter.tryInit(10_000, 0.001);
        return new Session(filter, day, created);
    }

    record Session(RBloomFilter<Long> filter, LocalDate day, boolean created) {
        Set<Long> seen(Collection<Long> candidates) {
            return created ? Set.of() : check(candidates, false);
        }

        // add returns true only for a new member. Concurrent requests may both pass contains,
        // but only the one which sets the bits first can serve that video.
        Set<Long> claim(Collection<Long> selected) {
            return check(selected, true);
        }

        private Set<Long> check(Collection<Long> ids, boolean write) {
            var calls = new HashMap<Long, CompletableFuture<Boolean>>();
            for (Long id : ids) {
                var future = write ? filter.addAsync(id) : filter.containsAsync(id);
                calls.put(id, future.toCompletableFuture());
            }
            var matched = new HashSet<Long>();
            calls.forEach((id, result) -> {
                if (result.join()) {
                    matched.add(id);
                }
            });
            return matched;
        }

        void expire() {
            // Redisson creates the bitmap on first add. Expire both it and its configuration after writing.
            filter.expire(day.plusDays(2).atStartOfDay(ZoneOffset.UTC).toInstant());
        }
    }
}
