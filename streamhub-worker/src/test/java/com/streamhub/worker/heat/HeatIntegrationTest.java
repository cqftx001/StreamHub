package com.streamhub.worker.heat;

import com.streamhub.common.event.KafkaTopics;
import com.streamhub.common.event.LikeChanged;
import com.streamhub.common.event.VideoDeleted;
import com.streamhub.common.event.VideoPublished;
import com.streamhub.common.messaging.EventPublisher;
import com.streamhub.common.redis.RedisKeys;
import com.streamhub.worker.WorkerTestInfrastructure;
import com.streamhub.worker.like.LikeWorker;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.FileSystemResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.ZSetOperations.TypedTuple;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.kafka.support.Acknowledgment;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.within;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;

// A distinct context gives this ranking its own Kafka, MySQL and Redis containers.
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE,
        properties = "spring.application.name=streamhub-heat-test")
@Import(WorkerTestInfrastructure.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class HeatIntegrationTest {
    @Autowired StringRedisTemplate redis;
    @Autowired EventPublisher publisher;
    @Autowired HotScores scores;
    @Autowired HeatWorker worker;
    @Autowired LikeWorker likes;
    @Autowired NewVideoPool newVideos;
    @Autowired JdbcTemplate jdbc;
    @Autowired HeatMapper heat;

    @BeforeAll
    void migrate() {
        var root = Files.isDirectory(Path.of("streamhub-video")) ? Path.of(".") : Path.of("..");
        var video = root.resolve("streamhub-video/src/main/resources/db/migration/video");
        var interaction = root.resolve("streamhub-interaction/src/main/resources/db/migration/interaction");
        new ResourceDatabasePopulator(
                new FileSystemResource(video.resolve("V3001__create_video_tables.sql")),
                new FileSystemResource(video.resolve("V3002__video_deletion.sql")),
                new FileSystemResource(interaction.resolve("V5001__like_write_behind.sql")),
                new FileSystemResource(interaction.resolve("V5002__comments_favorites.sql")))
                .execute(jdbc.getDataSource());
        likes.startWhenReady();
    }

    @BeforeEach
    void resetPools() {
        redis.delete(RedisKeys.hotRank());
        redis.delete(RedisKeys.newPool());
    }

    private void publish(long id, Instant at) {
        jdbc.update("""
                INSERT INTO video_info (id, author_id, title, md5, size_bytes, object_key, status, published_at, event_id)
                VALUES (?, 1, 'sample', REPEAT('a',32), 100, 'v', 'PUBLISHED', ?, UUID())
                """, id, LocalDateTime.ofInstant(at, ZoneOffset.UTC));
    }

    @Test
    void duplicateLikesAndDelayedUnlikeUseTheCommittedCount() throws Exception {
        Instant now = Instant.now();
        publish(701, now.minus(Duration.ofHours(14)));
        var like = LikeChanged.like(701, 4, now.minus(Duration.ofHours(12)));
        String rank = RedisKeys.hotRank();
        for (int i = 0; i < 2; i++) {
            publisher.publish(KafkaTopics.INTERACTION_LIKE, like).get(30, TimeUnit.SECONDS);
        }
        await().atMost(Duration.ofSeconds(45)).untilAsserted(() -> {
            assertThat(count(701)).isOne();
            assertThat(redis.opsForZSet().score(rank, "701")).isCloseTo(1.0 / 64, within(0.0001));
        });
        publisher.publish(KafkaTopics.INTERACTION_LIKE, LikeChanged.unlike(701, 4, now)).get(30, TimeUnit.SECONDS);
        await().atMost(Duration.ofSeconds(45)).untilAsserted(() -> {
            assertThat(count(701)).isZero();
            assertThat(redis.opsForZSet().score(rank, "701")).isNull();
        });
    }

    @Test
    void scanRecomputesStampedVideosAndClearsTheStampOnlyAfterTheScoreIsWritten() {
        Instant now = Instant.now();
        for (long id = 703; id <= 705; id++) {
            publish(id, now.minus(Duration.ofHours(2)));
        }
        // The API stamps count_updated_at in the transaction that changes the counts. 704 was stamped an
        // hour ago, as if the worker had been down: the stamp is still pending in MySQL, not lost with memory.
        jdbc.update("""
                INSERT INTO interaction_video_counter (video_id, comment_count, favorite_count, count_updated_at)
                VALUES (703, 2, 1, NOW(6)), (704, 0, 8, NOW(6) - INTERVAL 1 HOUR), (705, 1, 0, NULL)
                """);
        String rank = RedisKeys.hotRank();
        worker.scanCountChanges();
        // (0 likes + 2 x 2 comments + 3 x 1 favorite) / (2 h + 2)^1.5 = 7 / 8.
        assertThat(redis.opsForZSet().score(rank, "703")).isCloseTo(0.875, within(0.001));
        assertThat(redis.opsForZSet().score(rank, "704")).isCloseTo(3.0, within(0.001));
        // Not stamped: left to the five-minute rebuild.
        assertThat(redis.opsForZSet().score(rank, "705")).isNull();
        assertThat(pendingStamps()).isZero();

        jdbc.update("""
                UPDATE interaction_video_counter SET comment_count = 0, favorite_count = 0, count_updated_at = NOW(6)
                WHERE video_id = 703
                """);
        worker.scanCountChanges();
        assertThat(redis.opsForZSet().score(rank, "703")).isNull();
        assertThat(pendingStamps()).isZero();
    }

    @Test
    void failedRankingWriteKeepsTheStampForTheNextScan() {
        publish(706, Instant.now().minus(Duration.ofHours(2)));
        jdbc.update("INSERT INTO interaction_video_counter (video_id, favorite_count, count_updated_at) VALUES (706, 1, NOW(6))");
        String rank = RedisKeys.hotRank();
        redis.opsForValue().set(rank, "wrong-type");
        try {
            assertThatThrownBy(worker::scanCountChanges).hasStackTraceContaining("WRONGTYPE");
            assertThat(pendingStamps()).isOne();
        } finally {
            redis.delete(rank);
        }
        worker.scanCountChanges();
        assertThat(redis.opsForZSet().score(rank, "706")).isCloseTo(0.375, within(0.001));
        assertThat(pendingStamps()).isZero();
    }

    @Test
    void aChangeAfterTheReadStaysPending() {
        jdbc.update("""
                INSERT INTO interaction_video_counter (video_id, comment_count, count_updated_at)
                VALUES (707, 1, '2026-12-21 08:00:00.000001')
                """);
        var read = heat.pendingCounts(706, Long.MAX_VALUE, 10);
        assertThat(read).extracting(HeatMapper.CountChange::videoId).containsExactly(707L);
        // Another comment commits while the score is being written.
        jdbc.update("UPDATE interaction_video_counter SET count_updated_at = NOW(6) WHERE video_id = 707");
        assertThat(heat.markRefreshed(read)).isZero();
        assertThat(heat.pendingCounts(706, Long.MAX_VALUE, 10)).hasSize(1);
        assertThat(heat.markRefreshed(heat.pendingCounts(706, Long.MAX_VALUE, 10))).isOne();
    }

    private Long pendingStamps() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM interaction_video_counter WHERE count_updated_at IS NOT NULL",
                Long.class);
    }

    private Long count(long video) {
        return jdbc.queryForObject("SELECT like_count FROM interaction_video_counter WHERE video_id=?", Long.class, video);
    }

    @Test
    void redisFailureLeavesOffsetUncommittedAndRetryRepairsRanking() {
        var now = Instant.now();
        publish(702, now.minus(Duration.ofHours(2)));
        var events = List.of(LikeChanged.like(702, 8, now));
        var ack = mock(Acknowledgment.class);
        String key = RedisKeys.hotRank();
        redis.opsForValue().set(key, "wrong-type");
        try {
            assertThatThrownBy(() -> likes.consume(events, ack)).hasStackTraceContaining("WRONGTYPE");
            verifyNoInteractions(ack);
            assertThat(count(702)).isOne();
        } finally {
            redis.delete(key);
        }
        likes.consume(events, ack);
        verify(ack).acknowledge();
        assertThat(count(702)).isOne();
        assertThat(redis.opsForZSet().score(key, "702")).isCloseTo(0.125, within(0.001));
    }

    @Test
    void rebuildUsesCurrentCountersAndPublicationAgeForHotAndRecentVideos() {
        Instant now = Instant.now();
        var recent = now.minus(Duration.ofHours(2));
        var old = now.minus(Duration.ofHours(62));
        String rank = RedisKeys.hotRank();
        String pool = RedisKeys.newPool();
        for (long id = 710; id <= 715; id++) {
            publish(id, id < 712 ? old : recent);
            if (id != 714) {
                jdbc.update("""
                        INSERT INTO interaction_video_counter
                            (video_id, like_count, comment_count, favorite_count, play_count)
                        VALUES (?, 4, 3, 2, 90000)
                        """, id);
            }
            redis.opsForZSet().add(pool, Long.toString(id), (id < 712 ? old : recent).toEpochMilli());
        }
        redis.opsForZSet().add(rank, "710", 999);
        redis.opsForZSet().add(rank, "712", 123);
        redis.opsForZSet().add(rank, "714", 10);
        jdbc.update("UPDATE video_info SET status='DELETED' WHERE id=715");
        worker.rebuild();
        // 710 is old but still ranked. 711 aged out of the new pool. 712 is present in both.
        assertThat(redis.opsForZSet().range(rank, 0, -1)).containsExactlyInAnyOrder("710", "712", "713");
        assertThat(redis.opsForZSet().score(rank, "710")).isCloseTo(16.0 / 512, within(0.0001));
        assertThat(redis.opsForZSet().score(rank, "712")).isCloseTo(2.0, within(0.01));
        assertThat(redis.opsForZSet().score(rank, "713")).isCloseTo(2.0, within(0.01));
        jdbc.update("UPDATE interaction_video_counter SET like_count=0, comment_count=0, favorite_count=0 WHERE video_id=712");
        worker.rebuild();
        assertThat(redis.opsForZSet().score(rank, "712")).isNull();
    }

    @Test
    void rebuildReadsAllBatchesBeforeKeepingTheTopThousand() {
        String key = RedisKeys.hotRank();
        scores.update(Map.of(2001L, 2.0));
        scores.update(Map.of(2001L, 2.0));
        assertThat(redis.opsForZSet().score(key, "2001")).isEqualTo(2.0);
        // Drive all three query batches through the rebuild, with equal age and distinct weights.
        var ids = LongStream.rangeClosed(3001, 4005).boxed().toList();
        var published = LocalDateTime.now(ZoneOffset.UTC).minusHours(1);
        jdbc.batchUpdate("""
                INSERT INTO video_info (id, author_id, title, md5, size_bytes, object_key, status, published_at, event_id)
                VALUES (?, 1, 'sample', REPEAT('a',32), 100, 'v', 'PUBLISHED', ?, UUID())
                """, ids, 500, (statement, id) -> {
            statement.setLong(1, id);
            statement.setObject(2, published);
        });
        jdbc.update("""
                INSERT INTO interaction_video_counter (video_id, like_count)
                SELECT id, id FROM video_info WHERE id BETWEEN 3001 AND 4005
                """);
        double now = System.currentTimeMillis();
        var members = ids.stream().map(id -> TypedTuple.of(Long.toString(id), now)).collect(Collectors.toSet());
        redis.opsForZSet().add(RedisKeys.newPool(), members);
        worker.rebuild();
        assertThat(redis.opsForZSet().size(key)).isEqualTo(1000);
        assertThat(redis.opsForZSet().score(key, "2001")).isNull();
        assertThat(redis.opsForZSet().range(key, 0, 0)).containsExactly("3006");
        scores.update(Map.of(3006L, -1.0));
        assertThat(redis.opsForZSet().score(key, "3006")).isNull();
        scores.replace(Map.of());
        assertThat(redis.hasKey(key)).isFalse();
    }

    @Test
    void newPoolUsesPublishTimeAndDiscardsOldVideosAndDeletes() throws Exception {
        Instant now = Instant.now();
        String pool = RedisKeys.newPool();
        redis.opsForZSet().add(pool, "50", now.minus(Duration.ofHours(49)).toEpochMilli());
        var event = VideoPublished.of(51, 7, now);
        publisher.publish(KafkaTopics.VIDEO_PUBLISHED, event).get(30, TimeUnit.SECONDS);
        publisher.publish(KafkaTopics.VIDEO_PUBLISHED, event).get(30, TimeUnit.SECONDS);
        await().atMost(Duration.ofSeconds(45)).untilAsserted(() -> {
            assertThat(redis.opsForZSet().score(pool, "51")).isEqualTo((double) now.toEpochMilli());
            assertThat(redis.opsForZSet().score(pool, "50")).isNull();
        });
        redis.opsForZSet().add(RedisKeys.hotRank(), "51", 20);
        publisher.publish(KafkaTopics.VIDEO_DELETED, VideoDeleted.of(51, 7, now.plusMillis(1)))
                .get(30, TimeUnit.SECONDS);
        await().atMost(Duration.ofSeconds(45)).untilAsserted(() -> {
            assertThat(redis.opsForZSet().score(pool, "51")).isNull();
            assertThat(redis.opsForZSet().score(RedisKeys.hotRank(), "51")).isNull();
        });
        newVideos.published(event, mock(Acknowledgment.class));
        scores.update(Map.of(51L, 4.0));
        assertThat(redis.opsForZSet().score(pool, "51")).isNull();
        assertThat(redis.opsForZSet().score(RedisKeys.hotRank(), "51")).isNull();
    }
}
