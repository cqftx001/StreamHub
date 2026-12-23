package com.streamhub.feed.service;

import com.streamhub.common.port.FollowQuery;
import com.streamhub.common.port.VideoQuery;
import com.streamhub.common.port.VideoSummary;
import com.streamhub.common.redis.RedisKeys;
import com.streamhub.common.security.AuthenticatedAccount;
import com.streamhub.feed.config.RecallProperties;
import com.streamhub.feed.config.RecallProperties.Pool;
import com.streamhub.feed.controller.RecommendationController;
import com.streamhub.feed.error.FeedException;
import com.streamhub.feed.vo.FollowingFeedPage;
import com.streamhub.feed.vo.RecommendationPage;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.redisson.Redisson;
import org.redisson.api.RedissonClient;
import org.redisson.client.codec.StringCodec;
import org.redisson.config.Config;
import org.springframework.data.redis.connection.lettuce.LettuceConnectionFactory;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.testcontainers.containers.GenericContainer;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class RecommendationIntegrationTest {
    private static final Pool HEALTHY = new Pool(Duration.ofSeconds(2), Duration.ZERO, false);
    private static final Pool BROKEN = new Pool(Duration.ofSeconds(2), Duration.ZERO, true);
    private final GenericContainer<?> container = new GenericContainer<>("redis:7.4").withExposedPorts(6379);
    private LettuceConnectionFactory factory;
    private StringRedisTemplate redis;
    private RedissonClient client;
    private HotRanking ranking;
    private RecallPools pools;
    private final VideoQuery videos = ids -> {
        var result = new HashMap<Long, VideoSummary>();
        for (long id : ids) {
            if (id != 999) {
                result.put(id, new VideoSummary(id, id % 11, "video " + id, "cover", 3, true, Instant.now()));
            }
        }
        return result;
    };

    @BeforeAll
    void start() {
        container.start();
        factory = new LettuceConnectionFactory(container.getHost(), container.getMappedPort(6379));
        factory.afterPropertiesSet();
        redis = new StringRedisTemplate(factory);
        Config config = new Config().setCodec(StringCodec.INSTANCE).setThreads(2).setNettyThreads(2);
        config.useSingleServer().setAddress("redis://" + container.getHost() + ":" + container.getMappedPort(6379))
                .setConnectionMinimumIdleSize(1);
        client = Redisson.create(config);
        ranking = new HotRanking(redis, videos);
        long now = System.currentTimeMillis();
        for (int i = 1; i <= 80; i++) {
            redis.opsForZSet().add(RedisKeys.hotRank(), Integer.toString(i), 100 - i);
        }
        // No metadata for the top entry, and a stale new-pool member.
        redis.opsForZSet().add(RedisKeys.hotRank(), "999", 101);
        redis.opsForZSet().add(RedisKeys.newPool(), "299", now - Duration.ofHours(49).toMillis());
        for (int i = 1; i <= 10; i++) {
            redis.opsForZSet().add(RedisKeys.newPool(), Integer.toString(200 + i), now - i);
        }
        ranking.refresh();
    }

    @AfterEach
    void closeWorkers() {
        if (pools != null) {
            pools.close();
        }
    }

    @AfterAll
    void stop() {
        client.shutdown();
        factory.destroy();
        container.stop();
    }

    private RecommendationController api(Pool hot, Pool followed, Pool fresh) {
        FollowQuery follows = mock(FollowQuery.class);
        when(follows.followingAmong(anyLong(), anyCollection())).thenAnswer(call -> Set.copyOf(call.getArgument(1)));
        var following = new FollowingFeedService(new TimelineReader(redis), follows, videos);
        pools = new RecallPools(ranking, following, new RecallProperties(4, hot, followed, fresh));
        return new RecommendationController(new RecommendationService(pools, ranking, new DailyExposure(client), videos));
    }

    private AuthenticatedAccount fan(long id) {
        for (int i = 1; i <= 12; i++) {
            redis.opsForZSet().add(RedisKeys.inbox(id), Integer.toString(100 + i), 100 - i);
        }
        return new AuthenticatedAccount(id, 123);
    }

    private List<Long> ids(RecommendationPage page) {
        return page.items().stream().map(item -> Long.parseLong(item.videoId())).toList();
    }

    @Test
    void quotasAreInterleavedAndOnlyDeliveredCardsAreExposed() {
        var controller = api(HEALTHY, HEALTHY, HEALTHY);
        var me = fan(10);
        var first = controller.recommend(me, 10).getData();
        assertThat(ids(first)).containsExactly(1L, 101L, 3L, 2L, 102L, 4L, 201L, 5L, 103L, 6L);
        var second = ids(controller.recommend(me, 10).getData());
        assertThat(second).hasSize(10).doesNotContainAnyElementsOf(ids(first)).contains(7L, 104L, 202L);
        assertThat(ids(controller.recommend(fan(11), 10).getData())).containsExactlyElementsOf(ids(first));
        var key = RedisKeys.exposure(10, LocalDate.now(ZoneOffset.UTC));
        assertThat(redis.getExpire(key)).isBetween(1L, 172800L);
        assertThatThrownBy(() -> controller.recommend(me, 51)).isInstanceOf(FeedException.class);
    }

    @Test
    void sleepingPoolYieldsAllSlotsToHotWithinOneDeadline() {
        var slow = new Pool(Duration.ofMillis(50), Duration.ofSeconds(3), false);
        var healthy = new Pool(Duration.ofMillis(200), Duration.ZERO, false);
        var controller = api(healthy, slow, healthy);
        var me = fan(12);
        controller.recommend(fan(13), 10); // warm the connections and class loader
        long start = System.nanoTime();
        var result = ids(controller.recommend(me, 10).getData());
        var elapsed = Duration.ofNanos(System.nanoTime() - start);
        assertThat(result).hasSize(10).contains(201L).filteredOn(id -> id < 100).hasSize(9);
        // Include Redisson and assembly in the assertion against the longest configured timeout.
        assertThat(elapsed).isLessThan(healthy.timeout());
    }

    @Test
    void failedHotUsesLastSnapshotAndEmptyFollowingAndFailedFreshGiveUpTheirQuota() {
        var controller = api(BROKEN, HEALTHY, BROKEN);
        redis.delete(RedisKeys.hotRank());
        try {
            var page = controller.recommend(new AuthenticatedAccount(14, 1), 10).getData();
            assertThat(ids(page)).containsExactly(1L, 2L, 3L, 4L, 5L, 6L, 7L, 8L, 9L, 10L);
            assertThat(ids(controller.hot().getData())).hasSize(50).startsWith(1L, 2L).endsWith(50L);
        } finally {
            for (int i = 1; i <= 80; i++) {
                redis.opsForZSet().add(RedisKeys.hotRank(), Integer.toString(i), 100 - i);
            }
            redis.opsForZSet().add(RedisKeys.hotRank(), "999", 101);
        }
    }

    @Test
    void fallbackCanPageBeyondTheFirstHotBlock() {
        var controller = api(BROKEN, BROKEN, BROKEN);
        var me = new AuthenticatedAccount(17, 1);
        var delivered = new ArrayList<Long>();
        for (int i = 0; i < 5; i++) {
            delivered.addAll(ids(controller.recommend(me, 10).getData()));
        }
        assertThat(delivered).hasSize(50).doesNotHaveDuplicates().startsWith(1L).endsWith(50L);
    }

    @Test
    void concurrentRequestsCannotServeTheSameVideoTwice() {
        var controller = api(HEALTHY, HEALTHY, HEALTHY);
        var me = fan(15);
        var a = CompletableFuture.supplyAsync(() -> ids(controller.recommend(me, 10).getData()));
        var b = CompletableFuture.supplyAsync(() -> ids(controller.recommend(me, 10).getData()));
        var delivered = new ArrayList<>(a.join());
        delivered.addAll(b.join());
        assertThat(delivered).hasSize(20).doesNotHaveDuplicates();
    }

    @Test
    void overlapAndDeletedVideosDoNotConsumeSlotsAndAuthorsAreSpreadOut() {
        var controller = api(HEALTHY, HEALTHY, HEALTHY);
        var me = fan(16);
        redis.opsForZSet().add(RedisKeys.inbox(16), "1", 1000);
        redis.opsForZSet().add(RedisKeys.inbox(16), "12", 999);
        var page = controller.recommend(me, 10).getData();
        assertThat(ids(page)).hasSize(10).doesNotHaveDuplicates().doesNotContain(999L, 299L);
        var authors = page.items().stream().map(FollowingFeedPage.Item::authorId).toList();
        for (int i = 1; i < authors.size(); i++) {
            assertThat(authors.get(i)).isNotEqualTo(authors.get(i - 1));
        }
    }
}
