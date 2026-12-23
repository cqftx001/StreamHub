package com.streamhub.api.video;

import com.streamhub.api.TestInfrastructure;
import com.streamhub.api.support.AuthTestClient;
import com.streamhub.common.event.KafkaTopics;
import com.streamhub.common.event.VideoDeleted;
import com.streamhub.common.messaging.EventPublisher;
import com.streamhub.common.port.VideoCounterQuery;
import com.streamhub.common.port.VideoCounters;
import com.streamhub.common.port.VideoQuery;
import com.streamhub.common.redis.RedisKeys;
import com.streamhub.video.cache.VideoBloom;
import com.streamhub.video.cache.VideoCache;
import com.streamhub.video.cache.VideoCacheStore;
import com.streamhub.video.mapper.VideoDetailMapper;
import com.streamhub.video.service.DeletionDispatcher;
import com.streamhub.video.service.VideoEditService;
import com.streamhub.video.service.VideoUrls;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.mybatis.spring.SqlSessionTemplate;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.clearInvocations;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestInfrastructure.class)
class VideoDetailIntegrationTest {
    private static final Instant PUBLISHED_AT = Instant.parse("2026-12-01T01:02:03.456Z");
    private static final String DETAIL = "/api/v1/videos/{id}";

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired SqlSessionTemplate sql;
    @Autowired TransactionTemplate transactions;
    @Autowired VideoEditService edits;
    @Autowired DeletionDispatcher deletions;
    @MockitoSpyBean EventPublisher publisher;
    @Autowired VideoCache cache;
    @Autowired VideoCacheStore store;
    @Autowired VideoBloom bloom;
    @Autowired VideoQuery query;
    @Autowired RedissonClient redis;
    @MockitoSpyBean VideoDetailMapper mapper;
    @MockitoBean VideoUrls urls;
    @MockitoBean VideoCounterQuery counters;

    private void publish(long id, long author) {
        String md5 = UUID.randomUUID().toString().replace("-", "");
        jdbc.update("INSERT INTO video_media_file VALUES (?,100,'original','play.mp4','cover.jpg',4)", md5);
        jdbc.update("""
                INSERT INTO video_info (id,author_id,title,md5,size_bytes,object_key,status,published_at,event_id)
                VALUES (?,?,'original',?,100,'original','PUBLISHED',?,?)
                """, id, author, md5, java.sql.Timestamp.from(PUBLISHED_AT), UUID.randomUUID().toString());
        redis.getBloomFilter(RedisKeys.videoBloom()).add(id);
        when(urls.sign(anyString())).thenAnswer(c -> "https://example.test/" + c.getArgument(0));
    }

    @Test
    void detailAndBatchShareBothLevelsButNotCounters() throws Exception {
        var user = new AuthTestClient(mvc).registerAndLogin();
        publish(101, user.accountId());
        publish(102, user.accountId());
        when(counters.findCounters(List.of(101L))).thenReturn(Map.of(101L, new VideoCounters(101, 5, 6, 7, 8)));
        var batch = query.findSummaries(List.of(101L, 102L, 101L, 9999L));
        assertThat(batch).containsOnlyKeys(101L, 102L);
        assertThat(batch.get(101L).coverUrl()).endsWith("cover.jpg");
        verify(mapper).details(List.of(101L, 102L));
        var hash = redis.getMap(RedisKeys.videoDetail(101));
        assertThat(hash.remainTimeToLive()).isBetween(1_790_000L, 2_100_000L);
        assertThat(hash.get("detail").toString()).doesNotContain("https", "likeCount");
        var peer = new VideoCache(bloom, store, mapper, redis);
        try {
            assertThat(peer.find(List.of(101L)).get(101L).title()).isEqualTo("original");
        } finally {
            peer.close();
        }
        hash.delete(); // L1 should still serve the metadata
        mvc.perform(get(DETAIL, 101)).andExpect(status().isUnauthorized());
        mvc.perform(get(DETAIL, 101).header("Authorization", user.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.videoId").value("101"))
                .andExpect(jsonPath("$.data.playbackUrl").value("https://example.test/play.mp4"))
                .andExpect(jsonPath("$.data.likeCount").value(5)).andExpect(jsonPath("$.data.playCount").value(8));
        assertThat(hash.isExists()).isFalse();
        verify(mapper, times(1)).details(any());
    }

    @Test
    void bloomMissSkipsSqlAndFalsePositiveIsCachedForOneMinute() throws Exception {
        var user = new AuthTestClient(mvc).registerAndLogin();
        mvc.perform(get(DETAIL, 201).header("Authorization", user.bearer()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("VIDEO_1001"));
        verify(mapper, never()).details(any());
        redis.getBloomFilter(RedisKeys.videoBloom()).add(202L);
        assertThat(query.findSummaries(List.of(202L))).isEmpty();
        assertThat(query.findSummaries(List.of(202L))).isEmpty();
        verify(mapper).details(List.of(202L));
        assertThat(redis.getMap(RedisKeys.videoDetail(202)).remainTimeToLive()).isBetween(50_000L, 60_000L);
    }

    @Test
    void expiredHotVideoReturnsStaleDuringOneRefreshAcrossInstances() throws Exception {
        publish(301, 30);
        var ids = List.of(301L);
        redis.getScoredSortedSet(RedisKeys.hotRank()).add(99, "301");
        var old = cache.find(ids).get(301L);
        assertThat(store.read(ids).get(301L).refreshAt()).isLessThan(Long.MAX_VALUE);
        redis.getMap(RedisKeys.videoDetail(301)).put("detail",
                JsonMapper.builder().build().writeValueAsString(new VideoCacheStore.Entry(old, 0)));
        jdbc.update("UPDATE video_info SET title = 'fresh' WHERE id = 301");
        clearInvocations(mapper);
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            started.countDown();
            assertThat(release.await(10, TimeUnit.SECONDS)).isTrue();
            return sql.getMapper(VideoDetailMapper.class).details(ids);
        }).when(mapper).details(ids);
        var first = new VideoCache(bloom, store, mapper, redis);
        var second = new VideoCache(bloom, store, mapper, redis);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var requests = IntStream.range(0, 24).mapToObj(i -> pool.submit(() ->
                    (i % 2 == 0 ? first : second).find(ids).get(301L).title())).toList();
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue();
            for (var request : requests) {
                assertThat(request.get(3, TimeUnit.SECONDS)).isEqualTo("original");
            }
            release.countDown();
            await().untilAsserted(() -> assertThat(first.find(ids).get(301L).title()).isEqualTo("fresh"));
            await().untilAsserted(() -> assertThat(cache.find(ids).get(301L).title()).isEqualTo("fresh"));
            verify(mapper, times(1)).details(ids);
        } finally {
            release.countDown();
            first.close();
            second.close();
        }
    }

    @Test
    void authorEditEvictsBothInstancesAndDeletesAgainAfterCommit() throws Exception {
        var auth = new AuthTestClient(mvc);
        var owner = auth.registerAndLogin();
        var other = auth.registerAndLogin();
        publish(401, owner.accountId());
        var ids = List.of(401L);
        String body = "{\"title\":\" changed \"}";
        var peer = new VideoCache(bloom, store, mapper, redis);
        try {
            cache.find(ids);
            peer.find(ids);
            var hash = redis.getMap(RedisKeys.videoDetail(401));
            var before = hash.get("detail");
            String event = jdbc.queryForObject("SELECT event_id FROM video_info WHERE id=401", String.class);
            mvc.perform(put(DETAIL, 401).header("Authorization", other.bearer())
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isNotFound());
            mvc.perform(delete(DETAIL, 401).header("Authorization", other.bearer())).andExpect(status().isNotFound());
            mvc.perform(put(DETAIL, 401).header("Authorization", owner.bearer())
                    .contentType(MediaType.APPLICATION_JSON).content("{\"title\":\" \"}"))
                    .andExpect(status().isBadRequest());
            transactions.executeWithoutResult(tx -> {
                edits.delete(401, owner.accountId());
                tx.setRollbackOnly();
            });
            assertThat(hash.get("detail")).isEqualTo(before);
            verify(publisher, never()).publish(eq(KafkaTopics.VIDEO_DELETED), any());
            mvc.perform(put(DETAIL, 401).header("Authorization", owner.bearer())
                    .contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isOk());
            assertThat(hash.isExists()).isFalse();
            assertThat(jdbc.queryForObject("SELECT event_id FROM video_info WHERE id=401", String.class)).isEqualTo(event);
            assertThat(cache.find(ids).get(401L).title()).isEqualTo("changed");
            await().untilAsserted(() -> assertThat(peer.find(ids).get(401L).title()).isEqualTo("changed"));
            // Simulate a late write of the old value between the two invalidations.
            hash.put("detail", before);
            await().atMost(4, TimeUnit.SECONDS).until(() -> !hash.isExists());
            assertThat(peer.find(ids).get(401L).title()).isEqualTo("changed");
        } finally {
            peer.close();
        }
    }

    @Test
    void deleteHidesAllReadsAndScanRetriesTheOriginalEvent() throws Exception {
        var owner = new AuthTestClient(mvc).registerAndLogin();
        publish(501, owner.accountId());
        var ids = List.of(501L);
        assertThat(query.findSummaries(ids)).containsKey(501L);
        doReturn(CompletableFuture.failedFuture(new IllegalStateException("simulated outage")))
                .doCallRealMethod().when(publisher).publish(eq(KafkaTopics.VIDEO_DELETED), any());
        mvc.perform(delete(DETAIL, 501).header("Authorization", owner.bearer())).andExpect(status().isOk());
        assertThat(redis.getMap(RedisKeys.videoDetail(501)).isExists()).isFalse();
        assertThat(query.findSummaries(ids)).isEmpty();
        for (String path : List.of(DETAIL, DETAIL + "/status")) {
            mvc.perform(get(path, 501).header("Authorization", owner.bearer())).andExpect(status().isNotFound());
        }
        mvc.perform(delete(DETAIL, 501).header("Authorization", owner.bearer())).andExpect(status().isNotFound());
        assertThat(jdbc.update("""
                UPDATE video_info SET next_dispatch_at=NOW(3)
                WHERE id=501 AND status='DELETED' AND next_dispatch_at IS NOT NULL
                """)).isOne();
        deletions.recover();
        var events = ArgumentCaptor.forClass(VideoDeleted.class);
        verify(publisher, times(2)).publish(eq(KafkaTopics.VIDEO_DELETED), events.capture());
        assertThat(events.getAllValues().getFirst()).isEqualTo(events.getValue());
        assertThat(events.getValue().authorId()).isEqualTo(owner.accountId());
        await().untilAsserted(() -> assertThat(jdbc.queryForObject(
                "SELECT next_dispatch_at IS NULL FROM video_info WHERE id=501", Boolean.class)).isTrue());
    }

    @Test
    void outboxThenSqlUseTheSameTimeAndNumericIdOrder() throws Exception {
        var owner = new AuthTestClient(mvc).registerAndLogin();
        long author = owner.accountId();
        String path = "/api/v1/users/{id}/videos";
        String bearer = owner.bearer();
        long timestamp = PUBLISHED_AT.toEpochMilli();
        var outbox = redis.getScoredSortedSet(RedisKeys.outbox(author));
        for (long id : List.of(91L, 601L, 602L)) {
            publish(id, author);
            outbox.add(timestamp, Long.toString(id));
        }
        publish(603, author);
        jdbc.update("UPDATE video_info SET published_at = published_at - INTERVAL 1 SECOND WHERE id=603");
        publish(604, author);
        edits.delete(604, author);
        publish(605, author + 1);
        String cursor = timestamp + ":601";
        mvc.perform(get(path, author).param("size", "2").header("Authorization", bearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items.length()").value(2))
                .andExpect(jsonPath("$.data.items[0].videoId").value("602"))
                .andExpect(jsonPath("$.data.items[1].videoId").value("601"))
                .andExpect(jsonPath("$.data.nextCursor").value(cursor));
        verify(mapper, never()).byAuthor(anyLong(), any(), anyLong(), anyInt());
        mvc.perform(get(path, author).param("size", "2").param("cursor", cursor).header("Authorization", bearer))
                .andExpect(status().isOk()).andExpect(jsonPath("$.data.items.length()").value(2))
                .andExpect(jsonPath("$.data.items[0].videoId").value("91"))
                .andExpect(jsonPath("$.data.items[1].videoId").value("603"))
                .andExpect(jsonPath("$.data.nextCursor").doesNotExist());
        verify(mapper).byAuthor(author, Instant.ofEpochMilli(timestamp), 601, 3);
        for (String bad : List.of("bad", "1:9999999999999999999", "0:-1")) {
            mvc.perform(get(path, author).param("cursor", bad).header("Authorization", bearer))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VIDEO_1005"));
        }
        mvc.perform(get(path, author).param("size", "101").header("Authorization", bearer))
                .andExpect(status().isBadRequest());
    }

    @Test
    void concurrentColdReadersShareOneLoadAndReleaseTheLock() throws Exception {
        publish(701, 70);
        var ids = List.of(701L);
        var peer = new VideoCache(bloom, store, mapper, redis);
        var start = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var requests = IntStream.range(0, 16).mapToObj(i -> pool.submit(() -> {
                start.await();
                return (i % 2 == 0 ? peer : cache).find(ids).get(701L).title();
            })).toList();
            start.countDown();
            for (var request : requests) {
                assertThat(request.get(10, TimeUnit.SECONDS)).isEqualTo("original");
            }
            verify(mapper, times(1)).details(ids);
            assertThat(store.lock(701).isLocked()).isFalse();
            assertThat(store.read(ids).get(701L).refreshAt()).isEqualTo(Long.MAX_VALUE);
        } finally {
            peer.close();
        }
    }

    @Test
    void bloomRecoveryAndPendingReadDoNotHideANewPublication() {
        publish(801, 80);
        var ids = List.of(801L);
        jdbc.update("UPDATE video_info SET status='TRANSCODING', published_at=NULL WHERE id=801");
        redis.getBloomFilter(RedisKeys.videoBloom()).delete();
        bloom.recover();
        assertThat(bloom.candidates(ids)).containsExactly(801L);
        assertThat(query.findSummaries(ids)).isEmpty();
        assertThat(redis.getMap(RedisKeys.videoDetail(801)).isExists()).isFalse();
        jdbc.update("UPDATE video_info SET status='PUBLISHED', published_at=NOW(3) WHERE id=801");
        assertThat(query.findSummaries(ids)).containsOnlyKeys(801L);
    }
}
