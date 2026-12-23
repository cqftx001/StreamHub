package com.streamhub.feed.service;

import com.streamhub.common.port.FollowQuery;
import com.streamhub.common.port.VideoQuery;
import com.streamhub.common.port.VideoSummary;
import com.streamhub.feed.error.FeedErrorCode;
import com.streamhub.feed.error.FeedException;
import com.streamhub.feed.vo.FollowingFeedPage;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.PriorityQueue;
import java.util.Set;

/**
 * Read side of the following feed (flow ①): my inbox plus the outbox of every
 * PULL author I follow, merged by (time desc, videoId desc), de-duplicated by video id, then filtered by
 * the follow relation (unfollowed authors stay in the inbox) and by the video module (deleted videos stay
 * in timelines). Only eventual consistency is promised (C3): a fan-out that lands behind the cursor shows
 * up on the next refresh.
 */
@Service
public class FollowingFeedService {
    static final int MAX_SIZE = 50;
    /** Upper bound on candidates examined per request, so a run of filtered entries cannot loop forever. */
    static final int MAX_EXAMINED = 500;
    /**
     * Largest batch checked against MySQL at once. A batch starts at what the page still needs and doubles
     * while entries keep getting filtered, so a small page over a run of unfollowed or deleted videos costs
     * a handful of queries, not one per entry.
     */
    static final int MAX_BATCH = 100;
    /** Smallest Redis read per timeline, so that size=1 pages do not read two entries per round trip. */
    static final int MIN_CHUNK = 20;

    private final TimelineReader reader;
    private final FollowQuery follows;
    private final VideoQuery videos;

    public FollowingFeedService(TimelineReader reader, FollowQuery follows, VideoQuery videos) {
        this.reader = reader;
        this.follows = follows;
        this.videos = videos;
    }

    public FollowingFeedPage page(long userId, String cursorText, int size) {
        if (size < 1 || size > MAX_SIZE) {
            throw new FeedException(FeedErrorCode.INVALID_PAGE);
        }
        FeedCursor cursor = FeedCursor.parse(cursorText);
        var merge = new Merge(sources(userId), cursor, Math.max(size, MIN_CHUNK) + 1);

        List<Accepted> accepted = new ArrayList<>(size);
        TimelineEntry lastExamined = null;
        List<TimelineEntry> leftover = List.of();
        int examined = 0;
        int batchSize = 0;
        while (accepted.size() < size && examined < MAX_EXAMINED) {
            batchSize = Math.min(Math.min(Math.max(size - accepted.size(), batchSize * 2), MAX_BATCH),
                    MAX_EXAMINED - examined);
            List<TimelineEntry> batch = merge.take(batchSize);
            if (batch.isEmpty()) {
                break;
            }
            examined += batch.size();
            var summaries = visible(userId, batch);
            for (int i = 0; i < batch.size(); i++) {
                TimelineEntry entry = batch.get(i);
                lastExamined = entry;
                VideoSummary summary = summaries.get(entry.videoId());
                if (summary != null) {
                    accepted.add(new Accepted(entry, summary));
                    if (accepted.size() == size) {
                        leftover = batch.subList(i + 1, batch.size());
                        break;
                    }
                }
            }
        }
        String next = null;
        if (lastExamined != null && (!leftover.isEmpty() || merge.hasMore())) {
            next = FeedCursor.of(lastExamined).format();
        }
        return new FollowingFeedPage(accepted.stream().map(Accepted::toItem).toList(), next);
    }

    private List<String> sources(long userId) {
        List<String> keys = new ArrayList<>();
        keys.add(TimelineReader.inbox(userId));
        Set<Long> pulled = reader.pullAuthors(userId);
        if (!pulled.isEmpty()) {
            // The pull list can lag an unfollow (or an upgrade scan can race one); trust MySQL.
            for (long author : follows.followingAmong(userId, pulled)) {
                keys.add(TimelineReader.outbox(author));
            }
        }
        return keys;
    }

    /** Summaries of the published videos in {@code batch} whose author {@code userId} still follows. */
    private java.util.Map<Long, VideoSummary> visible(long userId, List<TimelineEntry> batch) {
        var summaries = new java.util.HashMap<>(videos.findSummaries(batch.stream().map(TimelineEntry::videoId).toList()));
        summaries.values().removeIf(summary -> !summary.published());
        if (summaries.isEmpty()) {
            return summaries;
        }
        Set<Long> authors = new HashSet<>();
        summaries.values().forEach(summary -> authors.add(summary.authorId()));
        Set<Long> followed = follows.followingAmong(userId, authors);
        summaries.values().removeIf(summary -> !followed.contains(summary.authorId()));
        return summaries;
    }

    private record Accepted(TimelineEntry entry, VideoSummary summary) {
        FollowingFeedPage.Item toItem() {
            Instant publishedAt = summary.publishedAt() != null ? summary.publishedAt()
                    : Instant.ofEpochMilli(entry.score());
            return new FollowingFeedPage.Item(Long.toString(entry.videoId()), Long.toString(summary.authorId()),
                    summary.title(), summary.coverUrl(), summary.durationSeconds(), publishedAt);
        }
    }

    /**
     * K-way merge over Redis timelines read in chunks. An entry is released only when no source can still
     * hold something that sorts before it: every source is either exhausted or has already been read down to
     * a score strictly below the entry's score. Redis breaks score ties by member string, not by numeric id,
     * so a chunk boundary inside one millisecond must not decide the order.
     */
    private final class Merge {
        private final List<Source> sources = new ArrayList<>();
        private final PriorityQueue<TimelineEntry> queue = new PriorityQueue<>(TimelineEntry.FEED_ORDER);
        private final Set<Long> seen = new HashSet<>();
        private final FeedCursor cursor;
        private final int chunk;

        Merge(List<String> keys, FeedCursor cursor, int chunk) {
            this.cursor = cursor;
            this.chunk = chunk;
            keys.forEach(key -> sources.add(new Source(key)));
            fetch(sources);
        }

        /** The next {@code count} distinct entries in feed order (fewer when the timelines run out). */
        List<TimelineEntry> take(int count) {
            List<TimelineEntry> batch = new ArrayList<>(count);
            TimelineEntry entry;
            while (batch.size() < count && (entry = next()) != null) {
                batch.add(entry);
            }
            return batch;
        }

        boolean hasMore() {
            return peek() != null;
        }

        private TimelineEntry next() {
            TimelineEntry entry = peek();
            if (entry != null) {
                queue.poll();
                seen.add(entry.videoId());
            }
            return entry;
        }

        private TimelineEntry peek() {
            while (true) {
                while (!queue.isEmpty() && seen.contains(queue.peek().videoId())) {
                    queue.poll(); // the same video from the inbox and an outbox (overlap during an upgrade)
                }
                TimelineEntry head = queue.peek();
                List<Source> behind = sources.stream()
                        .filter(source -> !source.exhausted && (head == null || source.frontier >= head.score()))
                        .toList();
                if (behind.isEmpty()) {
                    return head;
                }
                fetch(behind);
            }
        }

        private void fetch(List<Source> due) {
            long[] offsets = due.stream().mapToLong(source -> source.offset).toArray();
            var pages = reader.read(due.stream().map(source -> source.key).toList(), cursor.maxScore(), offsets, chunk);
            for (int i = 0; i < due.size(); i++) {
                Source source = due.get(i);
                List<TimelineEntry> page = pages.get(i);
                source.offset += page.size();
                source.exhausted = page.size() < chunk;
                for (TimelineEntry entry : page) {
                    source.frontier = Math.min(source.frontier, entry.score());
                    if (cursor.isAfter(entry) && !seen.contains(entry.videoId())) {
                        queue.add(entry);
                    }
                }
            }
        }
    }

    private static final class Source {
        final String key;
        long offset;
        boolean exhausted;
        double frontier = Double.POSITIVE_INFINITY;

        Source(String key) {
            this.key = key;
        }
    }
}
