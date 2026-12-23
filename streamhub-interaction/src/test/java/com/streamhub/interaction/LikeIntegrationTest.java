package com.streamhub.interaction;

import com.streamhub.common.event.KafkaTopics;
import com.streamhub.common.event.LikeChanged;
import com.streamhub.common.messaging.EventPublisher;
import com.streamhub.common.port.VideoCounterQuery;
import com.streamhub.common.port.VideoCounters;
import com.streamhub.common.port.VideoQuery;
import com.streamhub.common.port.VideoSummary;
import com.streamhub.common.redis.RedisKeys;
import com.streamhub.interaction.error.InteractionException;
import com.streamhub.interaction.service.LikeService;
import com.streamhub.interaction.service.LikeSets;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.testcontainers.service.connection.ServiceConnection;
import org.springframework.context.annotation.Bean;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.mysql.MySQLContainer;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@SpringBootTest(classes = LikeIntegrationTest.App.class, properties = "streamhub.likes.requests-per-minute=32")
class LikeIntegrationTest {
    @SpringBootApplication
    static class App {
        @Bean
        @ServiceConnection
        MySQLContainer mysql() {
            return new MySQLContainer("mysql:8.4");
        }

        @Bean
        @ServiceConnection(name = "redis")
        GenericContainer<?> redis() {
            return new GenericContainer<>("redis:7.4").withExposedPorts(6379);
        }
    }

    @Autowired StringRedisTemplate redis;
    @Autowired JdbcTemplate jdbc;
    @Autowired LikeService likes;
    @Autowired LikeSets sets;
    @Autowired VideoCounterQuery counters;
    @MockitoBean EventPublisher publisher;
    @MockitoBean VideoQuery videos;

    @BeforeEach
    void setup() {
        when(videos.findSummaries(any())).thenAnswer(call -> {
            long id = call.<List<Long>>getArgument(0).getFirst();
            return Map.of(id, new VideoSummary(id, 1, "demo", "cover", 10, true, Instant.now()));
        });
        when(publisher.publish(any(), any())).thenReturn(CompletableFuture.completedFuture(null));
    }

    @Test
    void concurrentColdLikesProduceOneChangeAndNoLostWrites() throws Exception {
        var start = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = IntStream.range(0, 24).mapToObj(i -> pool.submit(() -> {
                start.await();
                likes.change(101, 7, true);
                return null;
            })).toList();
            start.countDown();
            for (var future : futures) {
                future.get(15, TimeUnit.SECONDS);
            }
        }
        assertThat(counters.findCounters(List.of(101L)).get(101L).likeCount()).isOne();
        String key = RedisKeys.likeSetFor(101, 7);
        assertThat(redis.opsForSet().members(key)).containsExactlyInAnyOrder("0", "7");
        assertThat(redis.getExpire(key)).isGreaterThan(604800L);
        likes.change(101, 7, false);
        likes.change(101, 7, false);
        assertThat(counters.findCounters(List.of(101L)).get(101L).likeCount()).isZero();
        assertThat(redis.opsForSet().members(key)).containsExactly("0");
        var events = ArgumentCaptor.forClass(LikeChanged.class);
        verify(publisher, times(2)).publish(eq(KafkaTopics.INTERACTION_LIKE), events.capture());
        assertThat(events.getAllValues()).extracting(LikeChanged::delta).containsExactly(1, -1);
    }

    @Test
    void coldReadRefillsOnlyMissingShardsAndCachesStatsForOneSecond() {
        jdbc.update("INSERT INTO interaction_video_counter(video_id,like_count,comment_count) VALUES (102,50,8)");
        for (long user : List.of(50L, 51L, 52L)) {
            jdbc.update("INSERT INTO interaction_like_record VALUES (102,?,?,?,NOW(6))",
                    user, RedisKeys.likeShard(user), user == 52 ? 0 : 1);
        }
        var ids = List.of(102L, 103L);
        var stats = counters.findCounters(ids);
        assertThat(stats.get(102L)).isEqualTo(new VideoCounters(102, 2, 8, 0, 0));
        assertThat(stats.get(103L)).isEqualTo(VideoCounters.zero(103));
        assertThat(redis.opsForSet().members(RedisKeys.likeSetFor(102, 52))).doesNotContain("52");
        String key = RedisKeys.likeSetFor(102, 50);
        redis.expire(key, 30, TimeUnit.SECONDS);
        sets.change(102, 50, false);
        assertThat(counters.findCounters(ids).get(102L).likeCount()).isEqualTo(2);
        await().untilAsserted(() -> assertThat(counters.findCounters(ids).get(102L).likeCount()).isOne());
        assertThat(redis.getExpire(key)).isGreaterThan(604800L);
        redis.delete(key);
        assertThat(sets.change(102, 50, true)).isEmpty();
        assertThat(sets.counts(ids)).containsEntry(102L, 2L);
    }

    @Test
    void failedSendPersistsOriginalEventAndRepeatedLikeDoesNotSend() {
        when(publisher.publish(any(), any())).thenReturn(CompletableFuture.failedFuture(new RuntimeException("offline")));
        likes.change(104, 8, true);
        likes.change(104, 8, true);
        var event = ArgumentCaptor.forClass(LikeChanged.class);
        verify(publisher).publish(eq(KafkaTopics.INTERACTION_LIKE), event.capture());
        assertThat(jdbc.queryForObject("""
                SELECT event_id FROM interaction_like_compensation
                WHERE video_id=104 AND user_id=8 AND delta=1
                """, String.class)).isEqualTo(event.getValue().eventId());
    }

    @Test
    void sharedSlidingWindowForBothActionsAndUnavailableVideosAreRejected() {
        when(videos.findSummaries(List.of(105L))).thenReturn(Map.of());
        assertThatThrownBy(() -> likes.change(105, 9, true)).isInstanceOf(InteractionException.class)
                .hasMessage("Video not found");
        for (int i = 0; i < 31; i++) {
            likes.change(106, 9, false);
        }
        assertThatThrownBy(() -> likes.change(106, 9, true)).isInstanceOf(InteractionException.class)
                .hasMessage("Too many like requests");
        assertThat(redis.opsForZSet().size(RedisKeys.rateLimit("like", 9))).isEqualTo(32);
        verifyNoInteractions(publisher);
    }
}
