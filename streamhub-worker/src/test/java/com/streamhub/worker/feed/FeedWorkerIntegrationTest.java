package com.streamhub.worker.feed;

import com.streamhub.common.event.CreatorUpgradeRequested;
import com.streamhub.common.event.KafkaTopics;
import com.streamhub.common.event.UserFollowed;
import com.streamhub.common.event.UserUnfollowed;
import com.streamhub.common.event.VideoDeleted;
import com.streamhub.common.event.VideoPublished;
import com.streamhub.common.messaging.EventPublisher;
import com.streamhub.common.port.CreatorUpgradeCommand;
import com.streamhub.common.redis.RedisKeys;
import com.streamhub.worker.WorkerTestInfrastructure;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.FileSystemResource;
import org.springframework.dao.QueryTimeoutException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.reset;

/**
 * Flow ① write side against real MySQL (user tables from the user module's migration), Redis and Kafka.
 * A follower can see a video iff it is in their inbox, or its author is in their pull list and the video is
 * in the author's outbox; {@link #visible} checks exactly that.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "streamhub.feed.inbox-size=5", "streamhub.feed.fanout-batch=2", "streamhub.feed.backfill-size=100"})
@Import(WorkerTestInfrastructure.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FeedWorkerIntegrationTest {
    private static final AtomicLong IDS = new AtomicLong(System.currentTimeMillis() * 10);

    @Autowired JdbcTemplate jdbc;
    @Autowired StringRedisTemplate redis;
    @Autowired EventPublisher publisher;
    @Autowired FeedWorker worker;
    @Autowired FeedFanoutService fanout;
    @MockitoSpyBean CreatorUpgradeCommand upgrades;
    @MockitoSpyBean FeedTimelines timelines;

    @BeforeAll
    void migrate() {
        var root = Files.isDirectory(Path.of("streamhub-user")) ? Path.of(".") : Path.of("..");
        var script = root.resolve("streamhub-user/src/main/resources/db/migration/user/V2001__create_user_tables.sql");
        new ResourceDatabasePopulator(new FileSystemResource(script)).execute(jdbc.getDataSource());
        worker.startWhenReady();
    }

    @Test
    void pushModeFansOutInPagesAndKeepsOnlyTheNewestInboxEntries() throws Exception {
        long author = user("PUSH", false);
        List<Long> fans = fans(author, 5); // fan-out batch is 2, so three follower pages
        Instant base = Instant.parse("2026-12-01T00:00:00Z");
        List<Long> videos = new ArrayList<>();
        for (int i = 0; i < 7; i++) {
            long video = id();
            videos.add(video);
            send(KafkaTopics.VIDEO_PUBLISHED, VideoPublished.of(video, author, base.plusSeconds(i)));
        }
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() -> {
            assertThat(redis.opsForZSet().size(RedisKeys.outbox(author))).isEqualTo(7);
            for (long fan : fans) {
                assertThat(inbox(fan)).containsExactlyElementsOf(names(videos.subList(2, 7)));
            }
        });
        var score = redis.opsForZSet().score(RedisKeys.inbox(fans.getFirst()), videos.getLast().toString());
        assertThat(score).isEqualTo((double) base.plusSeconds(6).toEpochMilli());
        assertThat(redis.opsForValue().get(RedisKeys.fanoutMode(author))).isEqualTo("PUSH");
        assertThat(redis.getExpire(RedisKeys.fanoutMode(author), TimeUnit.SECONDS)).isBetween(1L, 600L);
    }

    @Test
    void pullModeOnlyWritesTheTimelineAndFollowsJoinOrLeaveThePullList() throws Exception {
        long author = user("PULL", true);
        long fan = user("PUSH", false);
        long video = id();
        send(KafkaTopics.VIDEO_PUBLISHED, VideoPublished.of(video, author, Instant.now()));
        await().atMost(Duration.ofSeconds(60)).until(() -> redis.opsForZSet().size(RedisKeys.outbox(author)) == 1);

        follow(fan, author);
        await().atMost(Duration.ofSeconds(60)).until(() -> pulls(fan).contains(Long.toString(author)));
        assertThat(redis.hasKey(RedisKeys.inbox(fan))).isFalse();
        assertThat(visible(fan, author, video)).isTrue();
        assertThat(redis.opsForValue().get(RedisKeys.fanoutMode(author))).isEqualTo("PULL");
        assertThat(redis.getExpire(RedisKeys.fanoutMode(author))).isEqualTo(-1L);

        unfollow(fan, author);
        await().atMost(Duration.ofSeconds(60)).until(() -> pulls(fan).isEmpty());
    }

    @Test
    void followingAPushAuthorBackfillsTheTimelineAndDeletesLeaveTheTimeline() throws Exception {
        long author = user("PUSH", false);
        Instant base = Instant.parse("2026-11-01T00:00:00Z");
        long first = id();
        long second = id();
        send(KafkaTopics.VIDEO_PUBLISHED, VideoPublished.of(first, author, base));
        send(KafkaTopics.VIDEO_PUBLISHED, VideoPublished.of(second, author, base.plusSeconds(1)));
        await().atMost(Duration.ofSeconds(60)).until(() -> redis.opsForZSet().size(RedisKeys.outbox(author)) == 2);

        long fan = user("PUSH", false);
        follow(fan, author);
        await().atMost(Duration.ofSeconds(60))
                .untilAsserted(() -> assertThat(inbox(fan)).containsExactly(names(List.of(first, second)).toArray(String[]::new)));
        assertThat(pulls(fan)).isEmpty();

        send(KafkaTopics.VIDEO_DELETED, VideoDeleted.of(second, author, Instant.now()));
        await().atMost(Duration.ofSeconds(60)).untilAsserted(() ->
                assertThat(redis.opsForZSet().range(RedisKeys.outbox(author), 0, -1)).containsExactly(Long.toString(first)));
        // The inbox is left alone; the read side drops videos the video module no longer returns.
        assertThat(inbox(fan)).contains(Long.toString(second));
    }

    /**
     * The delete of the newest video is consumed before its (earlier) publish. The
     * late publish, and a redelivery of it, must neither come back into the timeline nor reach any inbox,
     * so a new follower's back-fill holds only live videos.
     */
    @Test
    void publishArrivingAfterItsDeleteIsDroppedAndTakesNoBackfillSlot() {
        long author = user("PUSH", false);
        List<Long> fans = fans(author, 2);
        Instant base = Instant.parse("2026-11-20T00:00:00Z");
        List<Long> live = new ArrayList<>();
        for (int i = 0; i < 3; i++) {
            long video = id();
            live.add(video);
            fanout.published(VideoPublished.of(video, author, base.plusSeconds(i)));
        }
        long deleted = id();
        fanout.deleted(VideoDeleted.of(deleted, author, base.plusSeconds(10)));
        fanout.published(VideoPublished.of(deleted, author, base.plusSeconds(3)));
        fanout.published(VideoPublished.of(deleted, author, base.plusSeconds(3))); // redelivery

        assertThat(redis.opsForZSet().range(RedisKeys.outbox(author), 0, -1)).containsExactlyElementsOf(names(live));
        for (long fan : fans) {
            assertThat(inbox(fan)).containsExactlyElementsOf(names(live));
        }
        assertThat(redis.getExpire(RedisKeys.feedDeleted(deleted), TimeUnit.DAYS)).isBetween(6L, 7L);
        long newcomer = user("PUSH", false);
        jdbc.update("INSERT INTO user_follow (follower_id, followee_id) VALUES (?, ?)", newcomer, author);
        fanout.followed(UserFollowed.of(newcomer, author, Instant.now()));
        assertThat(inbox(newcomer)).containsExactlyElementsOf(names(live));
    }

    /**
     * The whole delete (tombstone and ZREM) runs after the publish passed its first
     * check and before its ZADD, and a follow is back-filled right after the ZADD, while the deleted id is
     * still in the outbox. The back-fill must skip it and top up with the oldest live work.
     */
    @Test
    void backfillInsideThePublishDeleteWindowSkipsTheDeletedVideoAndTopsUp() {
        long author = user("PUSH", false);
        Instant base = Instant.parse("2026-11-21T00:00:00Z");
        List<Long> live = publishTwenty(author, base);
        long racing = id();
        long newcomer = user("PUSH", false);
        doAnswer(call -> {
            fanout.deleted(VideoDeleted.of(racing, author, Instant.now()));
            call.callRealMethod();
            jdbc.update("INSERT INTO user_follow (follower_id, followee_id) VALUES (?, ?)", newcomer, author);
            fanout.followed(UserFollowed.of(newcomer, author, Instant.now()));
            return null;
        }).when(timelines).addToOutbox(eq(author), eq(racing), anyLong());
        try {
            fanout.published(VideoPublished.of(racing, author, base.plusSeconds(20)));
        } finally {
            reset(timelines);
        }
        assertThat(redis.opsForZSet().range(RedisKeys.outbox(author), 0, -1)).containsExactlyElementsOf(names(live));
        // inbox-size is 5 in this test, so the 20-entry back-fill keeps the newest 5 live works
        assertThat(inbox(newcomer)).containsExactlyElementsOf(names(live.subList(15, 20)));
        assertThat(timelines.recentOutbox(author, 20)).extracting(entry -> entry.getValue())
                .containsExactlyElementsOf(names(live).reversed());
    }

    /**
     * Full outbox: with 1000 works already in the outbox, a publish whose delete
     * completes before the ZADD must not trim the oldest work. The outbox ends with the original 1000.
     */
    @Test
    void anUnconfirmedWriteNeverTrimsAFullOutbox() {
        long author = user("PULL", true);
        long first = id();
        String key = RedisKeys.outbox(author);
        var original = new java.util.HashSet<org.springframework.data.redis.core.ZSetOperations.TypedTuple<String>>();
        for (int i = 0; i < 1000; i++) {
            original.add(org.springframework.data.redis.core.ZSetOperations.TypedTuple.of(Long.toString(first + i), (double) (1_000_000 + i)));
        }
        IDS.addAndGet(1000);
        redis.opsForZSet().add(key, original);
        long racing = id();
        doAnswer(call -> {
            fanout.deleted(VideoDeleted.of(racing, author, Instant.now()));
            return call.callRealMethod();
        }).when(timelines).addToOutbox(eq(author), eq(racing), anyLong());
        try {
            fanout.published(VideoPublished.of(racing, author, Instant.ofEpochMilli(2_000_000)));
        } finally {
            reset(timelines);
        }
        assertThat(redis.opsForZSet().size(key)).isEqualTo(1000);
        assertThat(redis.opsForZSet().score(key, Long.toString(first))).isEqualTo(1_000_000d);
        assertThat(redis.opsForZSet().score(key, Long.toString(racing))).isNull();
    }

    /**
     * Same window, and the ZADD succeeds but its reply is lost, so the listener fails
     * and the event is redelivered. The redelivery hits the tombstone on its first check and must still
     * remove the member before it is acknowledged.
     */
    @Test
    void redeliveryAfterALostZaddReplyRemovesTheDeletedVideo() {
        long author = user("PUSH", false);
        Instant base = Instant.parse("2026-11-22T00:00:00Z");
        List<Long> live = publishTwenty(author, base);
        long racing = id();
        doAnswer(call -> {
            fanout.deleted(VideoDeleted.of(racing, author, Instant.now()));
            call.callRealMethod();
            throw new QueryTimeoutException("reply lost");
        }).when(timelines).addToOutbox(eq(author), eq(racing), anyLong());
        var event = VideoPublished.of(racing, author, base.plusSeconds(20));
        try {
            org.assertj.core.api.Assertions.assertThatThrownBy(() -> fanout.published(event))
                    .isInstanceOf(QueryTimeoutException.class);
        } finally {
            reset(timelines);
        }
        assertThat(redis.opsForZSet().score(RedisKeys.outbox(author), Long.toString(racing))).isNotNull();
        fanout.published(event); // redelivery
        assertThat(redis.opsForZSet().range(RedisKeys.outbox(author), 0, -1)).containsExactlyElementsOf(names(live));
        assertThat(timelines.recentOutbox(author, 20)).hasSize(20);
    }

    private List<Long> publishTwenty(long author, Instant base) {
        List<Long> live = new ArrayList<>();
        for (int i = 0; i < 20; i++) {
            long video = id();
            live.add(video);
            fanout.published(VideoPublished.of(video, author, base.plusSeconds(i)));
        }
        return live;
    }

    /** Publish and delete of the same videos racing on two threads: no deleted video stays in the timeline. */
    @Test
    void concurrentDeletesNeverLeaveADeletedVideoInTheTimeline() throws Exception {
        long author = user("PULL", true);
        Instant base = Instant.parse("2026-11-25T00:00:00Z");
        List<Long> videos = LongStream.range(0, 200).mapToObj(i -> id()).toList();
        var publishing = CompletableFuture.runAsync(() -> videos.forEach(video ->
                fanout.published(VideoPublished.of(video, author, base.plusMillis(video % 1000)))));
        var deleting = CompletableFuture.runAsync(() -> videos.forEach(video ->
                fanout.deleted(VideoDeleted.of(video, author, Instant.now()))));
        CompletableFuture.allOf(publishing, deleting).get(60, TimeUnit.SECONDS);
        assertThat(redis.opsForZSet().size(RedisKeys.outbox(author))).isZero();
    }

    /**
     * 101 videos in one millisecond, ids 900–999 and 1000. Redis orders the tie by
     * member string ("999" > "1000"), so a rank cut used to keep 900 and drop 1000. The back-fill (100 here)
     * must keep the numerically newest 100, as the read side orders them.
     */
    @Test
    void backfillCutsATieGroupByNumericIdNotByString() {
        long author = user("PUSH", false);
        Instant tie = Instant.parse("2026-11-15T00:00:00Z");
        for (long video = 900; video <= 1000; video++) {
            fanout.published(VideoPublished.of(video, author, tie));
        }
        long fan = user("PUSH", false);
        jdbc.update("INSERT INTO user_follow (follower_id, followee_id) VALUES (?, ?)", fan, author);
        fanout.followed(UserFollowed.of(fan, author, Instant.now()));

        var members = redis.opsForZSet().range(RedisKeys.inbox(fan), 0, -1);
        assertThat(members).hasSize(5) // inbox-size is 5 in this test
                .containsExactlyInAnyOrderElementsOf(names(LongStream.rangeClosed(996, 1000).boxed().toList()));
    }

    /**
     * Followers who arrive while the first scan runs saw PUSH, so they only got a back-fill. The second scan
     * after the switch must still put the author into their pull list.
     */
    @Test
    void followDuringTheFirstScanIsCoveredByTheSecondScan() {
        long author = user("PUSH", true);
        List<Long> fans = fans(author, 3);
        long late = user("PUSH", false);
        doAnswer(call -> {
            jdbc.update("INSERT INTO user_follow (follower_id, followee_id) VALUES (?, ?)", late, author);
            return call.callRealMethod();
        }).when(upgrades).completeUpgrade(anyLong());
        try {
            fanout.upgrade(CreatorUpgradeRequested.of(author, 3, Instant.now()));
        } finally {
            reset(upgrades);
        }
        assertThat(mode(author)).isEqualTo("PULL");
        assertThat(redis.opsForValue().get(RedisKeys.fanoutMode(author))).isEqualTo("PULL");
        for (long fan : append(fans, late)) {
            assertThat(pulls(fan)).contains(Long.toString(author));
        }
        // Idempotent: a redelivered request rescans and changes nothing.
        fanout.upgrade(CreatorUpgradeRequested.of(author, 3, Instant.now()));
        assertThat(mode(author)).isEqualTo("PULL");
    }

    @Test
    void upgradeWithoutARequestStaysPush() {
        long author = user("PUSH", false);
        List<Long> fans = fans(author, 1);
        fanout.upgrade(CreatorUpgradeRequested.of(author, 1, Instant.now()));
        assertThat(mode(author)).isEqualTo("PUSH");
        assertThat(redis.opsForValue().get(RedisKeys.fanoutMode(author))).isNotEqualTo("PULL");
        assertThat(pulls(fans.getFirst())).doesNotContain(Long.toString(author));
    }

    /**
     * Keep publishing and following while the author is upgraded. Every follower, old or
     * new, must be able to see every video, whichever side of the switch it was published on.
     */
    @Test
    void upgradeWhilePublishingAndFollowingDropsNothing() throws Exception {
        long author = user("PUSH", true);
        List<Long> fans = new ArrayList<>(fans(author, 25));
        Instant base = Instant.parse("2026-12-10T00:00:00Z");
        List<Long> videos = new ArrayList<>();
        List<Long> joiners = new ArrayList<>();
        var publishing = CompletableFuture.runAsync(() -> {
            try {
                for (int i = 0; i < 40; i++) {
                    long video = id();
                    videos.add(video);
                    send(KafkaTopics.VIDEO_PUBLISHED, VideoPublished.of(video, author, base.plusMillis(i * 10L)));
                    if (i % 8 == 3) {
                        long joiner = user("PUSH", false);
                        joiners.add(joiner);
                        follow(joiner, author);
                    }
                    Thread.sleep(15);
                }
            } catch (Exception failure) {
                throw new IllegalStateException(failure);
            }
        });
        Thread.sleep(150);
        send(KafkaTopics.CREATOR_UPGRADE, CreatorUpgradeRequested.of(author, 25, Instant.now()));
        publishing.get(60, TimeUnit.SECONDS);
        fans.addAll(joiners);

        await().atMost(Duration.ofSeconds(90)).untilAsserted(() -> {
            assertThat(mode(author)).isEqualTo("PULL");
            assertThat(redis.opsForZSet().size(RedisKeys.outbox(author))).isEqualTo(40);
            for (long fan : fans) {
                for (long video : videos) {
                    assertThat(visible(fan, author, video)).as("fan %d video %d", fan, video).isTrue();
                }
            }
        });
        assertThat(redis.opsForValue().get(RedisKeys.fanoutMode(author))).isEqualTo("PULL");
    }

    private boolean visible(long fan, long author, long video) {
        String member = Long.toString(video);
        return redis.opsForZSet().score(RedisKeys.inbox(fan), member) != null
                || (pulls(fan).contains(Long.toString(author))
                && redis.opsForZSet().score(RedisKeys.outbox(author), member) != null);
    }

    private long user(String mode, boolean upgradeRequested) {
        long id = id();
        jdbc.update("INSERT INTO user_stat (user_id, fanout_mode, upgrade_requested) VALUES (?, ?, ?)",
                id, mode, upgradeRequested);
        return id;
    }

    private List<Long> fans(long author, int count) {
        List<Long> fans = new ArrayList<>();
        LongStream.range(0, count).forEach(i -> {
            long fan = user("PUSH", false);
            jdbc.update("INSERT INTO user_follow (follower_id, followee_id) VALUES (?, ?)", fan, author);
            fans.add(fan);
        });
        return fans;
    }

    private void follow(long fan, long author) throws Exception {
        jdbc.update("INSERT INTO user_follow (follower_id, followee_id) VALUES (?, ?)", fan, author);
        send(KafkaTopics.USER_FOLLOW, UserFollowed.of(fan, author, Instant.now()));
    }

    private void unfollow(long fan, long author) throws Exception {
        jdbc.update("DELETE FROM user_follow WHERE follower_id = ? AND followee_id = ?", fan, author);
        send(KafkaTopics.USER_FOLLOW, UserUnfollowed.of(fan, author, Instant.now()));
    }

    private void send(String topic, com.streamhub.common.event.DomainEvent event) throws Exception {
        publisher.publish(topic, event).get(30, TimeUnit.SECONDS);
    }

    private String mode(long author) {
        return jdbc.queryForObject("SELECT fanout_mode FROM user_stat WHERE user_id = ?", String.class, author);
    }

    private List<String> inbox(long fan) {
        var members = redis.opsForZSet().range(RedisKeys.inbox(fan), 0, -1);
        return members == null ? List.of() : List.copyOf(members);
    }

    private Set<String> pulls(long fan) {
        var members = redis.opsForSet().members(RedisKeys.pullFollow(fan));
        return members == null ? Set.of() : members;
    }

    private static List<String> names(List<Long> ids) {
        return ids.stream().map(String::valueOf).toList();
    }

    private static List<Long> append(List<Long> list, long value) {
        var copy = new ArrayList<>(list);
        copy.add(value);
        return copy;
    }

    private static long id() {
        return IDS.incrementAndGet();
    }
}
