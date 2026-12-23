package com.streamhub.worker.heat;

import com.streamhub.common.port.VideoCounters;

import java.time.Duration;
import java.time.Instant;

/** Hot score for the recommendation feed. Use the video's age (including fractional hours), never the arrival time of a like. */
final class HeatScore {
    private HeatScore() {}

    static double at(VideoCounters counters, Instant publishedAt, Instant now) {
        double hours = Math.max(0L, Duration.between(publishedAt, now).toMillis()) / 3_600_000.0;
        double interactions = Math.max(0L, counters.likeCount())
                + 2.0 * Math.max(0L, counters.commentCount())
                + 3.0 * Math.max(0L, counters.favoriteCount());
        return interactions / Math.pow(hours + 2.0, 1.5);
    }
}
