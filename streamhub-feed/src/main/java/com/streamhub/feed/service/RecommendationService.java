package com.streamhub.feed.service;

import com.streamhub.common.port.VideoQuery;
import com.streamhub.common.port.VideoSummary;
import com.streamhub.feed.error.FeedErrorCode;
import com.streamhub.feed.error.FeedException;
import com.streamhub.feed.vo.FollowingFeedPage;
import com.streamhub.feed.vo.RecommendationPage;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
public class RecommendationService {
    private enum Source { HOT, FOLLOWING, FRESH }

    private static final List<Source> ORDER = List.of(Source.HOT, Source.FOLLOWING, Source.HOT, Source.HOT,
            Source.FOLLOWING, Source.HOT, Source.FRESH, Source.HOT, Source.FOLLOWING, Source.HOT);
    private final RecallPools pools;
    private final HotRanking ranking;
    private final DailyExposure exposure;
    private final VideoQuery videos;

    RecommendationService(RecallPools pools, HotRanking ranking, DailyExposure exposure, VideoQuery videos) {
        this.pools = pools;
        this.ranking = ranking;
        this.exposure = exposure;
        this.videos = videos;
    }

    public RecommendationPage hot() {
        return pools.bounded(deadline -> {
            var ids = ranking.hot(0, 1000);
            return cards(ranking.firstPage(ids.isEmpty() ? ranking.cached() : ids));
        }, () -> cards(ranking.local(50)));
    }

    public RecommendationPage recommend(long user, int size) {
        if (size < 1 || size > FollowingFeedService.MAX_SIZE) {
            throw new FeedException(FeedErrorCode.INVALID_PAGE);
        }
        return pools.bounded(deadline -> live(user, size, deadline), () -> {
            var page = new ArrayList<>(ranking.local(size));
            spreadAuthors(page);
            return cards(page);
        });
    }

    private RecommendationPage live(long user, int size, long deadline) {
        var session = exposure.open(user);
        try {
            var candidates = pools.recall(user, size, session, deadline);
            var ids = new LinkedHashSet<>(candidates.following());
            ids.addAll(candidates.fresh());
            ids.removeAll(session.seen(ids));
            ids.addAll(candidates.hot());
            var available = published(List.copyOf(ids));
            var slots = new HashMap<Integer, VideoSummary>();
            while (!available.isEmpty() && slots.size() < size) {
                var picks = pick(candidates, size, slots.keySet(), available);
                if (picks.isEmpty()) {
                    break;
                }
                // Do not start an exposure write after the caller has already switched to the snapshot.
                if (Thread.currentThread().isInterrupted() || System.nanoTime() >= deadline) {
                    throw new java.util.concurrent.CancellationException();
                }
                Set<Long> won = session.claim(picks.values());
                picks.forEach((slot, id) -> {
                    var video = available.remove(id);
                    if (won.contains(id)) {
                        slots.put(slot, video);
                    }
                });
            }
            var ordered = new ArrayList<VideoSummary>();
            for (int i = 0; i < size; i++) {
                if (slots.containsKey(i)) {
                    ordered.add(slots.get(i));
                }
            }
            spreadAuthors(ordered);
            return cards(ordered);
        } finally {
            session.expire();
        }
    }

    // Reserve scarce fresh and following candidates before hot can take an overlapping id.
    // Empty slots from either pool then become hot slots.
    private Map<Integer, Long> pick(RecallPools.Candidates pools, int size, Set<Integer> filled,
                                    Map<Long, VideoSummary> available) {
        var picks = new HashMap<Integer, Long>();
        var remaining = new LinkedHashSet<>(available.keySet());
        for (Source source : List.of(Source.FRESH, Source.FOLLOWING, Source.HOT)) {
            var candidates = switch (source) {
                case HOT -> pools.hot();
                case FOLLOWING -> pools.following();
                case FRESH -> pools.fresh();
            };
            var it = candidates.iterator();
            for (int i = 0; i < size && it.hasNext(); i++) {
                if (filled.contains(i) || picks.containsKey(i)
                        || (source != Source.HOT && ORDER.get(i % 10) != source)) {
                    continue;
                }
                while (it.hasNext()) {
                    long id = it.next();
                    if (remaining.remove(id)) {
                        picks.put(i, id);
                        break;
                    }
                }
            }
        }
        return picks;
    }

    private Map<Long, VideoSummary> published(List<Long> ids) {
        if (ids.isEmpty()) {
            return new HashMap<>();
        }
        var result = new HashMap<>(videos.findSummaries(ids));
        result.values().removeIf(video -> !video.published());
        return result;
    }

    private static void spreadAuthors(List<VideoSummary> page) {
        for (int i = 1; i < page.size(); i++) {
            long previous = page.get(i - 1).authorId();
            if (page.get(i).authorId() == previous) {
                for (int j = i + 1; j < page.size(); j++) {
                    if (page.get(j).authorId() != previous) {
                        page.add(i, page.remove(j));
                        break;
                    }
                }
            }
        }
    }

    private static RecommendationPage cards(List<VideoSummary> videos) {
        return new RecommendationPage(videos.stream().map(v -> new FollowingFeedPage.Item(
                Long.toString(v.videoId()), Long.toString(v.authorId()), v.title(), v.coverUrl(),
                v.durationSeconds(), v.publishedAt())).toList());
    }
}
