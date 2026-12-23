package com.streamhub.worker.like;

import io.lettuce.core.cluster.RedisClusterClient;
import io.lettuce.core.cluster.SlotHash;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Map;
import java.util.concurrent.atomic.AtomicReferenceArray;

/** Keep a slot owner change visible until the next successful quiet reconciliation pass. */
@Component
public class LikeSlots {
    private static final Logger log = LoggerFactory.getLogger(LikeSlots.class);
    private final LettuceConnectionFactory connections;
    private volatile Map<String, Instant> postponed = Map.of();
    private final String[] owners = new String[16384];
    private final AtomicReferenceArray<Instant> changed = new AtomicReferenceArray<>(owners.length);

    public LikeSlots(LettuceConnectionFactory connections) {
        this.connections = connections;
    }

    @Scheduled(fixedDelay = 15000)
    public synchronized void refresh() {
        if (!(connections.getRequiredNativeClient() instanceof RedisClusterClient cluster)) {
            return;
        }
        cluster.refreshPartitions();
        var topology = cluster.getPartitions();
        var now = Instant.now();
        int moved = 0;
        for (int slot = 0; slot < owners.length; slot++) {
            var primary = topology.getMasterBySlot(slot);
            if (primary != null && observe(slot, primary.getNodeId(), now)) {
                moved++;
            }
        }
        if (moved > 0) {
            log.warn("Redis primary changed for {} slots, protecting likes until reconciliation", moved);
        }
    }

    boolean observe(int slot, String owner, Instant now) {
        String previous = owners[slot];
        owners[slot] = owner;
        if (previous == null || previous.equals(owner)) {
            return false;
        }
        changed.set(slot, now);
        return true;
    }

    Instant changedAt(String key) {
        var move = changed.get(SlotHash.getSlot(key));
        return move == null ? postponed.get(key) : move;
    }

    void complete(Instant cutoff, Map<String, Instant> deferred) {
        // One busy video must not leave unrelated works hashing to the same slot in recovery.
        postponed = Map.copyOf(deferred);
        for (int slot = 0; slot < owners.length; slot++) {
            Instant at = changed.get(slot);
            if (at != null && at.isBefore(cutoff)) {
                changed.compareAndSet(slot, at, null);
            }
        }
    }
}
