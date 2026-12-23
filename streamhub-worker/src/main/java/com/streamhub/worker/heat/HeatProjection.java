package com.streamhub.worker.heat;

import com.streamhub.common.port.VideoCounterQuery;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.ZoneOffset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
class HeatProjection {
    private static final int BATCH_SIZE = 500;
    private final HeatMapper mapper;
    private final HotScores ranking;
    private final VideoCounterQuery counters;

    HeatProjection(HeatMapper mapper, HotScores ranking, VideoCounterQuery counters) {
        this.mapper = mapper;
        this.ranking = ranking;
        this.counters = counters;
    }

    @Transactional
    public void refresh(List<Long> changed) {
        withRankingLock(() -> ranking.update(scores(changed, Instant.now())));
    }

    @Transactional
    public void rebuild() {
        withRankingLock(() -> {
            Instant now = Instant.now();
            ranking.replace(scores(ranking.candidates(now), now));
        });
    }

    // The transaction pins GET_LOCK and RELEASE_LOCK to one physical connection. Read the candidate
    // set under the same lock as incremental writes so a rebuild can't overwrite a newer update.
    private void withRankingLock(Runnable action) {
        if (!Integer.valueOf(1).equals(mapper.lockRanking())) {
            throw new IllegalStateException("Heat ranking busy");
        }
        try {
            action.run();
        } finally {
            mapper.unlockRanking();
        }
    }

    private Map<Long, Double> scores(List<Long> ids, Instant now) {
        var scores = new HashMap<Long, Double>();
        for (int start = 0; start < ids.size(); start += BATCH_SIZE) {
            var batch = ids.subList(start, Math.min(start + BATCH_SIZE, ids.size()));
            var counts = counters.findCounters(batch);
            // Missing publications must also be removed from the live ranking on incremental updates.
            batch.forEach(id -> scores.put(id, 0.0));
            for (var video : mapper.publications(batch)) {
                var published = video.publishedAt().toInstant(ZoneOffset.UTC);
                scores.put(video.videoId(), HeatScore.at(counts.get(video.videoId()), published, now));
            }
        }
        return scores;
    }
}
