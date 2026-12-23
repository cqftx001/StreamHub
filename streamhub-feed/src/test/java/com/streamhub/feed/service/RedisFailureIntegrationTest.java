package com.streamhub.feed.service;

import com.streamhub.common.event.VideoDeleted;
import com.streamhub.common.port.VideoQuery;
import com.streamhub.common.port.VideoSummary;
import com.streamhub.common.redis.RedisKeys;
import com.streamhub.common.security.AuthenticatedAccount;
import com.streamhub.feed.config.RecallProperties;
import com.streamhub.feed.controller.RecommendationController;
import com.streamhub.feed.vo.FollowingFeedPage;
import com.streamhub.feed.vo.RecommendationPage;
import org.junit.jupiter.api.Test;
import org.redisson.Redisson;
import org.redisson.client.codec.StringCodec;
import org.redisson.config.Config;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

class RedisFailureIntegrationTest {
    private static final Duration LIMIT = Duration.ofMillis(50);

    @Test
    void pausedAndDisconnectedRedisReturnCompleteLocalCardsWithinTheRequestBudget() throws Exception {
        try (var redis = new GenericContainer<>("redis:7.4").withExposedPorts(6379)) {
            redis.start();
            var factory = new LettuceConnectionFactory(redis.getHost(), redis.getMappedPort(6379));
            factory.afterPropertiesSet();
            var template = new StringRedisTemplate(factory);
            var config = new Config().setCodec(StringCodec.INSTANCE).setThreads(2).setNettyThreads(2);
            config.useSingleServer().setAddress("redis://" + redis.getHost() + ":" + redis.getMappedPort(6379))
                    .setConnectionMinimumIdleSize(1).setRetryAttempts(0);
            var client = Redisson.create(config);
            var failure = new AtomicBoolean();
            VideoQuery videos = ids -> {
                if (failure.get()) {
                    throw new IllegalStateException("Redis-backed metadata cache unavailable");
                }
                var result = new HashMap<Long, VideoSummary>();
                for (long id : ids) {
                    result.put(id, new VideoSummary(id, id, "video " + id, "cover" + id, 3, true, Instant.now()));
                }
                return result;
            };
            var ranking = new HotRanking(template, videos);
            var pool = new RecallProperties.Pool(LIMIT, Duration.ZERO, false);
            var following = mock(FollowingFeedService.class);
            when(following.page(anyLong(), isNull(), anyInt())).thenReturn(new FollowingFeedPage(List.of(), null));
            var pools = new RecallPools(ranking, following,
                    new RecallProperties(4, pool, pool, pool));
            try {
                for (int i = 1; i <= 60; i++) {
                    template.opsForZSet().add(RedisKeys.hotRank(), Integer.toString(i), 100 - i);
                }
                ranking.refresh();
                var controller = new RecommendationController(new RecommendationService(
                        pools, ranking, new DailyExposure(client), videos));
                for (int i = 1; i <= 3; i++) {
                    controller.recommend(new AuthenticatedAccount(i, 1), 10);
                    controller.hot();
                }
                failure.set(true);
                check(controller, 9);
                failure.set(false);
                var pause = redis.execInContainer("redis-cli", "CLIENT", "PAUSE", "1000", "ALL");
                assertThat(pause.getStdout().trim()).isEqualTo("OK");
                check(controller, 10);
                failure.set(true);
                redis.stop();
                check(controller, 11);
                ranking.onDelete(VideoDeleted.of(1, 1, Instant.now()));
                assertThat(controller.recommend(new AuthenticatedAccount(12, 1), 10).getData().items())
                        .hasSize(10).noneMatch(card -> card.videoId().equals("1"));
            } finally {
                pools.close();
                client.shutdown();
                factory.destroy();
            }
        }
    }

    private static void check(RecommendationController api, long user) {
        long start = System.nanoTime();
        RecommendationPage page = api.recommend(new AuthenticatedAccount(user, 1), 10).getData();
        var elapsed = Duration.ofNanos(System.nanoTime() - start);
        assertThat(elapsed).isLessThan(LIMIT);
        assertThat(page.items()).hasSize(10);
        assertThat(page.items().getFirst().coverUrl()).isEqualTo("cover1");
        assertThat(page.items().stream().map(item -> item.videoId()).toList())
                .containsExactlyElementsOf(List.of("1", "2", "3", "4", "5", "6", "7", "8", "9", "10"));
        assertThat(api.hot().getData().items()).hasSize(50);
    }
}
