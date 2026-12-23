package com.streamhub.worker.like;

import com.streamhub.common.event.KafkaTopics;
import com.streamhub.common.event.LikeChanged;
import com.streamhub.common.messaging.EventPublisher;
import com.streamhub.common.redis.RedisKeys;
import com.streamhub.worker.WorkerTestInfrastructure;
import io.lettuce.core.cluster.SlotHash;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.FileSystemResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.datasource.init.ResourceDatabasePopulator;
import org.springframework.kafka.support.Acknowledgment;

import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import(WorkerTestInfrastructure.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class LikeWorkerIntegrationTest {
    @Autowired JdbcTemplate jdbc;
    @Autowired LikeWriteService writes;
    @Autowired LikeWorker worker;
    @Autowired LikeSlots slots;
    @Autowired LikeReconciler reconciler;
    @Autowired EventPublisher publisher;
    @Autowired StringRedisTemplate redis;
    @Autowired LikeWriteMapper mapper;

    @BeforeAll
    void migrate() {
        var root = Files.isDirectory(Path.of("streamhub-interaction")) ? Path.of(".") : Path.of("..");
        var script = root.resolve("streamhub-interaction/src/main/resources/db/migration/interaction/"
                + "V5001__like_write_behind.sql");
        new ResourceDatabasePopulator(new FileSystemResource(script)).execute(jdbc.getDataSource());
        worker.startWhenReady();
    }

    @Test
    void duplicateBatchesOldRetriesAndFirstUnlikeNeverDoubleCount() {
        var at = Instant.parse("2026-01-01T00:00:00Z");
        var first = LikeChanged.like(11, 1, at);
        var second = LikeChanged.like(11, 2, at);
        var off = LikeChanged.unlike(11, 1, at.plusSeconds(1));
        writes.persist(List.of(first, first, second));
        writes.persist(List.of(first, second));
        assertCounts(11, 2);
        writes.persist(List.of(off, first, second));
        writes.persist(List.of(off, first));
        assertCounts(11, 1);
        writes.persist(List.of(LikeChanged.unlike(11, 3, at.plusSeconds(5))));
        writes.persist(List.of(LikeChanged.like(11, 3, at)));
        assertCounts(11, 1);
        writes.persist(List.of(LikeChanged.like(11, 1, at.plusSeconds(2)), off));
        assertCounts(11, 2);
    }

    @Test
    void counterFailureRollsBackDetailsAndDoesNotAcknowledge() {
        var ack = mock(Acknowledgment.class);
        jdbc.execute("""
                ALTER TABLE interaction_video_counter ADD CONSTRAINT reject_counter CHECK (video_id != 12)
                """);
        try {
            assertThatThrownBy(() -> worker.consume(List.of(LikeChanged.like(12, 2, Instant.now())), ack))
                    .hasStackTraceContaining("reject_counter");
            verifyNoInteractions(ack);
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM interaction_like_record WHERE video_id=12",
                    Long.class)).isZero();
        } finally {
            jdbc.execute("ALTER TABLE interaction_video_counter DROP CHECK reject_counter");
        }
    }

    @Test
    void compensationPublishesOriginalEventToKafkaAndDeletesOnlyAfterConfirmation() {
        var event = LikeChanged.like(13, 6, Instant.now().truncatedTo(ChronoUnit.MICROS));
        jdbc.update("""
                INSERT INTO interaction_like_compensation(event_id,video_id,user_id,delta,occurred_at)
                VALUES (?,13,6,1,?)
                """, event.eventId(), Timestamp.from(event.occurredAt()));
        assertThat(mapper.pending()).contains(event);
        worker.retry();
        await().atMost(40, TimeUnit.SECONDS).untilAsserted(() -> {
            assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM interaction_like_compensation WHERE video_id=13",
                    Long.class)).isZero();
            assertCounts(13, 1);
            assertThat(jdbc.queryForObject("SELECT event_at FROM interaction_like_record WHERE video_id=13",
                    Timestamp.class).toInstant()).isEqualTo(event.occurredAt());
        });
    }

    @Test
    void alternatingEventsConvergeAcrossRedisRelationsAndCounter() throws Exception {
        var at = Instant.now().truncatedTo(ChronoUnit.MICROS);
        String key = RedisKeys.likeSetFor(14, 8);
        redis.opsForSet().add(key, "0");
        for (int i = 0; i < 4; i++) {
            var time = at.plusMillis(i);
            boolean like = i % 2 == 0;
            if (like) {
                redis.opsForSet().add(key, "8");
            } else {
                redis.opsForSet().remove(key, "8");
            }
            var event = like ? LikeChanged.like(14, 8, time) : LikeChanged.unlike(14, 8, time);
            publisher.publish(KafkaTopics.INTERACTION_LIKE, event).get(10, TimeUnit.SECONDS);
            publisher.publish(KafkaTopics.INTERACTION_LIKE, event).get(10, TimeUnit.SECONDS);
            await().atMost(30, TimeUnit.SECONDS).untilAsserted(() -> assertCounts(14, redis.opsForSet().size(key) - 1));
        }
    }

    private void assertCounts(long video, long expected) {
        assertThat(jdbc.queryForObject("""
                SELECT COUNT(*) FROM interaction_like_record WHERE video_id=? AND status=1
                """, Long.class, video)).isEqualTo(expected);
        assertThat(jdbc.queryForObject("""
                SELECT COALESCE(SUM(like_count),0) FROM interaction_video_counter WHERE video_id=?
                """, Long.class, video)).isEqualTo(expected);
    }

    @Test
    void auditDiscoversRedisOnlyWorkSkipsRecentChangesAndFixesDrift() {
        String key = RedisKeys.likeSetFor(21, 28);
        redis.opsForSet().add(key, "0", "28");
        redis.expire(key, 604_800 + 240, TimeUnit.SECONDS);
        reconciler.reconcile();
        assertCounts(21, 0);
        redis.expire(key, 604_800, TimeUnit.SECONDS);
        reconciler.reconcile();
        assertCounts(21, 1);
        jdbc.update("UPDATE interaction_video_counter SET like_count=81 WHERE video_id=21");
        assertThat(reconciler.reconcileVideo(21, Instant.now().minusSeconds(300))).isFalse();
        age(21);
        assertThat(reconciler.reconcileVideo(21, Instant.now().minusSeconds(300))).isTrue();
        assertCounts(21, 1);
        redis.delete(key);
        reconciler.reconcile();
        assertCounts(21, 1);
        redis.opsForSet().add(key, "0");
        assertThat(reconciler.reconcileVideo(21, Instant.now().minusSeconds(200))).isTrue();
        assertCounts(21, 0);
    }

    @Test
    void failoverUsesSqlOnlyForAffectedSlotsAndStopsAfterRepair() {
        long video = 22;
        long first = 27;
        long second = 28;
        String a = RedisKeys.likeSetFor(video, first);
        String b = RedisKeys.likeSetFor(video, second);
        assertThat(a).isNotEqualTo(b);
        var old = Instant.now().minusSeconds(3600);
        writes.persist(List.of(LikeChanged.like(video, first, old)));
        age(video);
        redis.opsForSet().add(a, "0");
        redis.opsForSet().add(b, "0", "28");
        int slot = SlotHash.getSlot(a);
        slots.observe(slot, "old", old);
        slots.observe(slot, "new", old.plusSeconds(10));
        reconciler.reconcile();
        assertThat(redis.opsForSet().members(a)).containsExactlyInAnyOrder("0", "27");
        assertThat(redis.opsForSet().members(b)).containsExactlyInAnyOrder("0", "28");
        assertCounts(video, 2);
        assertThat(slots.changedAt(a)).isNull();
        redis.opsForSet().remove(a, "27");
        age(video);
        reconciler.reconcile();
        assertCounts(video, 1);
    }

    @Test
    void deferredBusyVideoDoesNotExtendProtectionForAnotherWorkInTheSameSlot() {
        long busy = 31;
        String first = RedisKeys.likeSetFor(busy, 41);
        int slot = SlotHash.getSlot(first);
        long quiet = LongStream.range(1000, 500_000)
                .filter(id -> SlotHash.getSlot(RedisKeys.likeSetFor(id, 41)) == slot)
                .findFirst().orElseThrow();
        String second = RedisKeys.likeSetFor(quiet, 41);
        var old = Instant.now().minusSeconds(3600);
        writes.persist(List.of(LikeChanged.like(busy, 41, old), LikeChanged.like(quiet, 41, old)));
        age(quiet);
        slots.observe(slot, "previous", old);
        slots.observe(slot, "replacement", old.plusSeconds(1));
        redis.opsForSet().add(first, "0");
        redis.opsForSet().add(second, "0");
        reconciler.reconcile();
        assertThat(slots.changedAt(first)).isNotNull();
        assertThat(slots.changedAt(second)).isNull();
        assertThat(redis.opsForSet().members(first)).containsExactly("0");
        assertThat(redis.opsForSet().members(second)).contains("41");
        age(busy);
        redis.opsForSet().remove(second, "41");
        reconciler.reconcile();
        assertThat(slots.changedAt(first)).isNull();
        assertThat(redis.opsForSet().members(first)).contains("41");
        assertCounts(quiet, 0);
    }

    private void age(long video) {
        jdbc.update("UPDATE interaction_video_counter SET like_updated_at=NOW() - INTERVAL 1 HOUR WHERE video_id=?", video);
    }
}
