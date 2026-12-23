package com.streamhub.worker.heat;

import com.streamhub.common.port.VideoCounters;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

class HeatScoreTest {
    private static final Instant PUBLISHED = Instant.parse("2026-12-01T00:00:00Z");

    @Test
    void onlyCurrentLikesCommentsAndFavoritesContribute() {
        var counts = new VideoCounters(1, 4, 3, 2, 90_000);
        assertThat(HeatScore.at(counts, PUBLISHED, PUBLISHED.plus(Duration.ofHours(2)))).isEqualTo(2.0);
        assertThat(HeatScore.at(new VideoCounters(1, 0, 0, 0, 90_000), PUBLISHED, PUBLISHED)).isZero();
        assertThat(HeatScore.at(new VideoCounters(1, -1, 0, 0, 0), PUBLISHED, PUBLISHED)).isZero();
    }

    @Test
    void ageUsesFractionalHoursAndCannotBecomeNegativeWithClockSkew() {
        var like = new VideoCounters(1, 1, 0, 0, 0);
        assertThat(HeatScore.at(like, PUBLISHED, PUBLISHED.plus(Duration.ofMinutes(30))))
                .isCloseTo(1.0 / Math.pow(2.5, 1.5), within(1e-12));
        assertThat(HeatScore.at(like, PUBLISHED, PUBLISHED.minusSeconds(30)))
                .isEqualTo(HeatScore.at(like, PUBLISHED, PUBLISHED));
    }
}
