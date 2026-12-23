package com.streamhub.common.port;

import java.util.Collection;
import java.util.Map;

/**
 * Video counters. Implemented by the interaction module, which owns
 * {@code interaction_video_counter}; the like count may come from Redis (sum of SCARD over the shards).
 */
public interface VideoCounterQuery {

    /** Counters keyed by video id; every requested id is present (zeros when nothing was recorded). */
    Map<Long, VideoCounters> findCounters(Collection<Long> videoIds);
}
