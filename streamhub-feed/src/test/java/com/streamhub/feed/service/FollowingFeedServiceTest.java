package com.streamhub.feed.service;

import com.streamhub.common.api.CursorPage;
import com.streamhub.common.port.FanoutMode;
import com.streamhub.common.port.FollowQuery;
import com.streamhub.common.port.VideoQuery;
import com.streamhub.common.port.VideoSummary;
import com.streamhub.common.redis.RedisKeys;
import com.streamhub.feed.error.FeedException;
import com.streamhub.feed.vo.FollowingFeedPage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.data.redis.connection.RedisStandaloneConfiguration;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;

import java.time.Instant;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * Read side of flow ① against a real Redis. The worker's fan-out is replaced by writing the inbox, outbox
 * and pull list directly (the worker has its own tests). Follows and videos come from in-memory ports that
 * count calls, so the tests can assert how many MySQL round trips a page costs.
 */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FollowingFeedServiceTest {
    private static final AtomicLong USERS = new AtomicLong(1_000_000);
    private static final long T0 = Instant.parse("2026-12-01T00:00:00Z").toEpochMilli();

    private final GenericContainer<?> container = new GenericContainer<>("redis:7.4").withExposedPorts(6379);
    private LettuceConnectionFactory connections;
    private StringRedisTemplate redis;
    private FakeFollows follows;
    private FakeVideos videos;
    private FollowingFeedService feed;
    private long me;

    @BeforeAll
    void startRedis() {
        container.start();
        connections = new LettuceConnectionFactory(
                new RedisStandaloneConfiguration(container.getHost(), container.getMappedPort(6379)));
        connections.afterPropertiesSet();
        connections.start();
        redis = new StringRedisTemplate(connections);
    }

    @AfterAll
    void stopRedis() {
        connections.destroy();
        container.stop();
    }

    @BeforeEach
    void setUp() {
        follows = new FakeFollows();
        videos = new FakeVideos();
        feed = new FollowingFeedService(new TimelineReader(redis), follows, videos);
        me = USERS.incrementAndGet();
    }

    /**
     * Inbox (PUSH author) + outbox (PULL author) merge in (time, id) order. The overlap of an upgrade puts
     * the same video in both; a tie group of 30 videos in one millisecond is wider than a Redis read chunk
     * (at least 21), and ids "9..." vs "10..." sort differently as strings and as numbers. Paging must neither
     * repeat nor skip anything, and must drop the stale pull-list author's and the deleted videos.
     */
    @Test
    void mergesInboxAndPullOutboxesInOrderWithoutDuplicatesAcrossPages() {
        long pushAuthor = USERS.incrementAndGet();
        long pullAuthor = USERS.incrementAndGet();
        long stranger = USERS.incrementAndGet();
        follows.follow(me, pushAuthor);
        follows.follow(me, pullAuthor);
        List<Long> expected = new ArrayList<>();
        long id = 9_000_000_000L;
        for (int i = 0; i < 5; i++) {
            long video = videos.publish(++id, pushAuthor, T0 + i * 1000L);
            inbox(me, video, T0 + i * 1000L);
            expected.add(video);
        }
        long tie = T0 + 2500;
        long shortId = 90_000_000L;
        for (int i = 0; i < 30; i++) {
            long video = videos.publish(i % 2 == 0 ? ++id : ++shortId, pullAuthor, tie);
            outbox(pullAuthor, video, tie);
            expected.add(video);
        }
        long both = videos.publish(++id, pullAuthor, T0 + 4500);
        outbox(pullAuthor, both, T0 + 4500);
        inbox(me, both, T0 + 4500); // pushed before the upgrade, pulled after it
        expected.add(both);
        pullFollow(me, pullAuthor);
        long foreign = videos.publish(++id, stranger, T0 + 3000); // stale pull-list entry, never followed
        outbox(stranger, foreign, T0 + 3000);
        pullFollow(me, stranger);
        inbox(me, ++id, T0 + 3500); // deleted: the video module no longer returns it

        expected.sort((a, b) -> {
            int byTime = Long.compare(videos.millis(b), videos.millis(a));
            return byTime != 0 ? byTime : Long.compare(b, a);
        });
        assertThat(readAll(3)).containsExactlyElementsOf(expected);
        assertThat(readAll(1)).containsExactlyElementsOf(expected);
        assertThat(readAll(50)).containsExactlyElementsOf(expected);
    }

    @Test
    void unfollowedAuthorsDisappearEvenThoughTheirVideosStayInTimelines() {
        long pushAuthor = USERS.incrementAndGet();
        long pullAuthor = USERS.incrementAndGet();
        follows.follow(me, pushAuthor);
        follows.follow(me, pullAuthor);
        long pushed = videos.publish(1, pushAuthor, T0);
        inbox(me, pushed, T0);
        long pulled = videos.publish(2, pullAuthor, T0 + 1);
        outbox(pullAuthor, pulled, T0 + 1);
        pullFollow(me, pullAuthor);
        assertThat(readAll(10)).containsExactly(pulled, pushed);

        // The worker removes the pull-list entry later; the feed must not wait for it.
        follows.unfollow(me, pushAuthor);
        follows.unfollow(me, pullAuthor);
        assertThat(readAll(10)).isEmpty();
    }

    @Test
    void returnsSummariesAndRejectsBadPagesAndCursors() {
        long author = USERS.incrementAndGet();
        follows.follow(me, author);
        long video = videos.publish(7, author, T0 + 7);
        inbox(me, video, T0 + 7);

        FollowingFeedPage page = feed.page(me, null, 1);
        assertThat(page.items()).singleElement().satisfies(item -> {
            assertThat(item.videoId()).isEqualTo("7");
            assertThat(item.authorId()).isEqualTo(Long.toString(author));
            assertThat(item.title()).isEqualTo("video 7");
            assertThat(item.publishedAt()).isEqualTo(Instant.ofEpochMilli(T0 + 7));
        });
        assertThat(page.nextCursor()).isNull();
        for (int size : List.of(0, 51)) {
            assertThatThrownBy(() -> feed.page(me, null, size)).isInstanceOf(FeedException.class);
        }
        for (String cursor : List.of("abc", "1:0", "99999999999999999:1", "1:99999999999999999999")) {
            assertThatThrownBy(() -> feed.page(me, cursor, 10)).isInstanceOf(FeedException.class);
        }
    }

    /**
     * 550 published videos of an author I no longer follow, ids and scores 2–551,
     * above one visible video (id and score 1). A size-1 page used to query MySQL once per entry (500 times)
     * and a size-49 page examined 539 entries. Batches now grow while entries are filtered and never pass the
     * 500 budget; the next page continues right after the last examined entry, so nothing is read twice or
     * skipped.
     */
    @Test
    void longRunsOfFilteredEntriesCostFewQueriesStayWithinTheBudgetAndSkipNothing() {
        long gone = USERS.incrementAndGet();
        long kept = USERS.incrementAndGet();
        follows.follow(me, kept);
        for (long video = 2; video <= 551; video++) {
            inbox(me, videos.publish(video, gone, video), video);
        }
        inbox(me, videos.publish(1, kept, 1), 1);

        for (int size : List.of(1, 49)) {
            videos.reset();
            follows.reset();
            FollowingFeedPage first = feed.page(me, null, size);
            assertThat(first.items()).isEmpty();
            assertThat(first.nextCursor()).isEqualTo("52:52");
            assertThat(videos.examined).hasSize(500);
            assertThat(videos.calls).isLessThanOrEqualTo(11);
            assertThat(follows.calls).isLessThanOrEqualTo(11);

            FollowingFeedPage second = feed.page(me, first.nextCursor(), size);
            assertThat(second.items()).extracting(FollowingFeedPage.Item::videoId).containsExactly("1");
            assertThat(second.nextCursor()).isNull();
            assertThat(videos.examined).as("every entry examined exactly once")
                    .doesNotHaveDuplicates().hasSize(551);
        }
    }

    private List<Long> readAll(int size) {
        var ids = new LinkedHashSet<Long>();
        String cursor = null;
        for (int page = 0; page < 100; page++) {
            FollowingFeedPage result = feed.page(me, cursor, size);
            assertThat(result.items().size()).isLessThanOrEqualTo(size);
            for (var item : result.items()) {
                assertThat(ids.add(Long.parseLong(item.videoId()))).as("duplicate %s", item.videoId()).isTrue();
            }
            cursor = result.nextCursor();
            if (cursor == null) {
                return new ArrayList<>(ids);
            }
        }
        throw new AssertionError("feed did not end");
    }

    private void inbox(long user, long video, long score) {
        redis.opsForZSet().add(RedisKeys.inbox(user), Long.toString(video), score);
    }

    private void outbox(long author, long video, long score) {
        redis.opsForZSet().add(RedisKeys.outbox(author), Long.toString(video), score);
    }

    private void pullFollow(long user, long author) {
        redis.opsForSet().add(RedisKeys.pullFollow(user), Long.toString(author));
    }

    private static final class FakeFollows implements FollowQuery {
        private final Map<Long, Set<Long>> following = new HashMap<>();
        int calls;

        void follow(long user, long author) {
            following.computeIfAbsent(user, key -> new HashSet<>()).add(author);
        }

        void unfollow(long user, long author) {
            following.getOrDefault(user, new HashSet<>()).remove(author);
        }

        void reset() {
            calls = 0;
        }

        @Override
        public Set<Long> followingAmong(long userId, Collection<Long> authorIds) {
            calls++;
            Set<Long> result = new HashSet<>(authorIds);
            result.retainAll(following.getOrDefault(userId, Set.of()));
            return result;
        }

        @Override
        public CursorPage<Long> followers(long authorId, Long cursor, int size) {
            throw new UnsupportedOperationException();
        }

        @Override
        public CursorPage<Long> followees(long userId, Long cursor, int size) {
            throw new UnsupportedOperationException();
        }

        @Override
        public boolean isFollowing(long followerId, long followeeId) {
            throw new UnsupportedOperationException();
        }

        @Override
        public FanoutMode fanoutMode(long authorId) {
            throw new UnsupportedOperationException();
        }
    }

    private static final class FakeVideos implements VideoQuery {
        private final Map<Long, VideoSummary> summaries = new HashMap<>();
        final List<Long> examined = new ArrayList<>();
        int calls;

        long publish(long id, long author, long millis) {
            summaries.put(id, new VideoSummary(id, author, "video " + id, "cover-" + id, 4, true,
                    Instant.ofEpochMilli(millis)));
            return id;
        }

        long millis(long id) {
            return summaries.get(id).publishedAt().toEpochMilli();
        }

        void reset() {
            calls = 0;
            examined.clear();
        }

        @Override
        public Map<Long, VideoSummary> findSummaries(Collection<Long> videoIds) {
            calls++;
            examined.addAll(videoIds);
            Map<Long, VideoSummary> result = new HashMap<>();
            for (long id : videoIds) {
                if (summaries.containsKey(id)) {
                    result.put(id, summaries.get(id));
                }
            }
            return result;
        }
    }
}
