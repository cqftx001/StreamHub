package com.streamhub.worker.heat;

import com.streamhub.common.port.VideoCounterQuery;
import com.streamhub.common.port.VideoCounters;
import org.springframework.stereotype.Component;

import java.util.Collection;
import java.util.HashMap;
import java.util.Map;

/** The worker needs committed counts, without the API's short-lived cache or a Redis shard read. */
@Component
class HeatCounters implements VideoCounterQuery {
    private final HeatMapper mapper;

    HeatCounters(HeatMapper mapper) {
        this.mapper = mapper;
    }

    @Override
    public Map<Long, VideoCounters> findCounters(Collection<Long> videoIds) {
        if (videoIds.isEmpty()) {
            return Map.of();
        }
        var result = new HashMap<Long, VideoCounters>();
        for (var row : mapper.counters(videoIds)) {
            result.put(row.videoId(), row);
        }
        videoIds.forEach(id -> result.computeIfAbsent(id, VideoCounters::zero));
        return result;
    }
}
