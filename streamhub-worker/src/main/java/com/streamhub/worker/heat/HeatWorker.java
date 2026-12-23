package com.streamhub.worker.heat;

import com.streamhub.worker.like.LikeWorker;
import org.springframework.context.event.EventListener;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class HeatWorker {
    static final int SCAN_PAGE = 1000;
    private final HeatMapper mapper;
    private final HeatProjection projection;
    private volatile boolean ready;
    private volatile boolean scanReady;

    HeatWorker(HeatMapper mapper, HeatProjection projection) {
        this.mapper = mapper;
        this.projection = projection;
    }

    // Flyway runs in the API. The worker can start before it has installed both modules.
    private boolean ready() {
        if (!ready) {
            ready = mapper.ready();
        }
        return ready;
    }

    @EventListener
    void likes(LikeWorker.CountsCommitted event) {
        if (ready()) {
            projection.refresh(event.videoIds());
        }
    }

    /**
     * The API stamps {@code count_updated_at} in the transaction that changes a comment or favorite count.
     * Every 10 seconds, recompute the stamped videos and clear each stamp that has not moved since it was
     * read. The stamp lives in MySQL, so a worker restart or a failed ranking write leaves it pending for
     * the next scan. However many comments a hot video gets, it is one row and one recomputation per scan.
     * One scan walks the pending rows once in video id order, up to the largest id pending when it
     * started, so rows stamped again or added during the scan wait for the next one instead of keeping
     * this one going. Scores are absolute, so several workers
     * scanning the same rows is harmless.
     */
    @Scheduled(fixedDelay = 10_000, initialDelay = 10_000)
    synchronized void scanCountChanges() {
        if (!scanReady) {
            scanReady = ready() && mapper.countScanReady();
            if (!scanReady) {
                return;
            }
        }
        Long upperVideo = mapper.maxPendingVideo();
        if (upperVideo == null) {
            return;
        }
        long afterVideo = 0;
        while (true) {
            var page = mapper.pendingCounts(afterVideo, upperVideo, SCAN_PAGE);
            if (page.isEmpty()) {
                return;
            }
            projection.refresh(page.stream().map(HeatMapper.CountChange::videoId).toList());
            mapper.markRefreshed(page);
            if (page.size() < SCAN_PAGE) {
                return;
            }
            afterVideo = page.getLast().videoId();
        }
    }

    @Scheduled(fixedRate = 300_000, initialDelay = 300_000)
    void rebuild() {
        if (ready()) {
            projection.rebuild();
        }
    }
}
