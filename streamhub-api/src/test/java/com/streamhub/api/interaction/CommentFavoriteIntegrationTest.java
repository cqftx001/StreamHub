package com.streamhub.api.interaction;

import com.jayway.jsonpath.JsonPath;
import com.streamhub.api.TestInfrastructure;
import com.streamhub.api.support.AuthTestClient;
import com.streamhub.api.support.AuthTestClient.TestUser;
import com.streamhub.common.port.VideoCounterQuery;
import com.streamhub.common.redis.RedisKeys;
import com.streamhub.video.service.VideoUrls;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.redisson.api.RedissonClient;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@Import(TestInfrastructure.class)
class CommentFavoriteIntegrationTest {
    private static final AtomicLong IDS = new AtomicLong(9_300_000);

    @Autowired MockMvc mvc;
    @Autowired JdbcTemplate jdbc;
    @Autowired RedissonClient redisson;
    @Autowired VideoCounterQuery counters;
    @MockitoBean VideoUrls urls;

    private TestUser alice;
    private TestUser bob;

    @BeforeEach
    void users() throws Exception {
        when(urls.sign(anyString())).thenAnswer(c -> "https://example.test/" + c.getArgument(0));
        var auth = new AuthTestClient(mvc);
        alice = auth.registerAndLogin();
        bob = auth.registerAndLogin();
    }

    private long publish(String status) {
        long id = IDS.incrementAndGet();
        String md5 = UUID.randomUUID().toString().replace("-", "");
        jdbc.update("INSERT INTO video_media_file VALUES (?,100,'original','play.mp4','cover.jpg',4)", md5);
        jdbc.update("""
                INSERT INTO video_info (id,author_id,title,md5,size_bytes,object_key,status,published_at,event_id)
                VALUES (?,?,'clip',?,100,'original',?,?,?)
                """, id, 42, md5, status, "PUBLISHED".equals(status) ? Timestamp.from(Instant.now()) : null,
                UUID.randomUUID().toString());
        redisson.getBloomFilter(RedisKeys.videoBloom()).add(id);
        return id;
    }

    private ResultActions comment(TestUser user, long video, String content, String parentId) throws Exception {
        String body = parentId == null ? "{\"content\":\"" + content + "\"}"
                : "{\"content\":\"" + content + "\",\"parentId\":\"" + parentId + "\"}";
        return mvc.perform(post("/api/v1/videos/{id}/comments", video).header("Authorization", user.bearer())
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private String commentId(TestUser user, long video, String content, String parentId) throws Exception {
        var response = comment(user, video, content, parentId).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return JsonPath.read(response, "$.data.id");
    }

    private String page(TestUser user, String url, Object... vars) throws Exception {
        return mvc.perform(get(url, vars).header("Authorization", user.bearer()))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
    }

    private long commentCount(long video) {
        return counters.findCounters(List.of(video)).get(video).commentCount();
    }

    private long favoriteCount(long video) {
        return counters.findCounters(List.of(video)).get(video).favoriteCount();
    }

    @Test
    void commentsPageNewestFirstWithFirstThreeRepliesAndCountsMatch() throws Exception {
        long video = publish("PUBLISHED");
        var roots = new ArrayList<String>();
        for (int i = 0; i < 5; i++) {
            roots.add(commentId(alice, video, "top " + i, null));
        }
        // Four replies under the newest comment, one of them answering another reply.
        String newest = roots.getLast();
        var replies = new ArrayList<String>();
        for (int i = 0; i < 3; i++) {
            replies.add(commentId(bob, video, "reply " + i, newest));
        }
        String nested = commentId(alice, video, "reply to bob", replies.get(1));
        assertThat(commentCount(video)).isEqualTo(9);

        String first = page(bob, "/api/v1/videos/{id}/comments?size=2", video);
        assertThat(JsonPath.<List<String>>read(first, "$.data.items[*].id")).containsExactly(roots.get(4), roots.get(3));
        assertThat(JsonPath.<Integer>read(first, "$.data.items[0].replyCount")).isEqualTo(4);
        assertThat(JsonPath.<List<String>>read(first, "$.data.items[0].replies[*].id")).containsExactlyElementsOf(replies);
        assertThat(JsonPath.<List<String>>read(first, "$.data.items[1].replies")).isEmpty();
        String cursor = JsonPath.read(first, "$.data.nextCursor");

        String second = page(bob, "/api/v1/videos/{id}/comments?size=2&cursor={c}", video, cursor);
        assertThat(JsonPath.<List<String>>read(second, "$.data.items[*].id")).containsExactly(roots.get(2), roots.get(1));
        String third = page(bob, "/api/v1/videos/{id}/comments?size=2&cursor={c}", video,
                JsonPath.<String>read(second, "$.data.nextCursor"));
        assertThat(JsonPath.<List<String>>read(third, "$.data.items[*].id")).containsExactly(roots.getFirst());
        assertThat(JsonPath.<Object>read(third, "$.data.nextCursor")).isNull();

        // The fourth reply is reachable through the thread, and keeps who it answers.
        String thread = page(bob, "/api/v1/comments/{id}/replies?size=3", newest);
        String rest = page(bob, "/api/v1/comments/{id}/replies?size=3&cursor={c}", newest,
                JsonPath.<String>read(thread, "$.data.nextCursor"));
        assertThat(JsonPath.<List<String>>read(rest, "$.data.items[*].id")).containsExactly(nested);
        assertThat(JsonPath.<String>read(rest, "$.data.items[0].rootId")).isEqualTo(newest);
        assertThat(JsonPath.<String>read(rest, "$.data.items[0].parentId")).isEqualTo(replies.get(1));
        assertThat(JsonPath.<String>read(rest, "$.data.items[0].replyToUserId")).isEqualTo(Long.toString(bob.accountId()));

        mvc.perform(get("/api/v1/videos/{id}/comments?size=0", video).header("Authorization", bob.bearer()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INTERACTION_1004"));
        mvc.perform(get("/api/v1/videos/{id}/comments?cursor=abc", video).header("Authorization", bob.bearer()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INTERACTION_1004"));
    }

    @Test
    void onlyTheAuthorDeletesAndDeletingATopCommentRemovesItsThread() throws Exception {
        long video = publish("PUBLISHED");
        String root = commentId(alice, video, "root", null);
        String reply = commentId(bob, video, "bob reply", root);
        commentId(alice, video, "alice reply", reply);
        String other = commentId(bob, video, "other", null);
        assertThat(commentCount(video)).isEqualTo(4);

        mvc.perform(delete("/api/v1/comments/{id}", root).header("Authorization", bob.bearer()))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("INTERACTION_1006"));
        mvc.perform(delete("/api/v1/comments/{id}", "123").header("Authorization", bob.bearer()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("INTERACTION_1005"));
        mvc.perform(delete("/api/v1/comments/{id}", root)).andExpect(status().isUnauthorized());
        assertThat(commentCount(video)).isEqualTo(4);

        // Bob deletes his own reply: only that row goes.
        mvc.perform(delete("/api/v1/comments/{id}", reply).header("Authorization", bob.bearer()))
                .andExpect(status().isOk());
        assertThat(commentCount(video)).isEqualTo(3);
        assertThat(JsonPath.<Integer>read(page(alice, "/api/v1/videos/{id}/comments", video),
                "$.data.items[1].replyCount")).isEqualTo(1);

        // Alice deletes the root: the remaining reply in its thread goes with it; a repeat is a no-op.
        for (int i = 0; i < 2; i++) {
            mvc.perform(delete("/api/v1/comments/{id}", root).header("Authorization", alice.bearer()))
                    .andExpect(status().isOk());
        }
        assertThat(commentCount(video)).isEqualTo(1);
        String list = page(alice, "/api/v1/videos/{id}/comments", video);
        assertThat(JsonPath.<List<String>>read(list, "$.data.items[*].id")).containsExactly(other);
        assertThat(jdbc.queryForObject("SELECT comment_count FROM interaction_video_counter WHERE video_id=?",
                Long.class, video)).isEqualTo(1);

        // A deleted thread takes no new replies.
        comment(bob, video, "late", root).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("INTERACTION_1005"));
        assertThat(commentCount(video)).isEqualTo(1);
    }

    @Test
    void commentInputIsValidated() throws Exception {
        long video = publish("PUBLISHED");
        long other = publish("PUBLISHED");
        long draft = publish("TRANSCODING");
        comment(alice, video, " ", null).andExpect(status().isBadRequest());
        comment(alice, video, "x".repeat(501), null).andExpect(status().isBadRequest());
        comment(alice, draft, "hi", null).andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("INTERACTION_1001"));
        String elsewhere = commentId(alice, other, "elsewhere", null);
        // A parent from another video is rejected.
        comment(alice, video, "cross", elsewhere).andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/videos/{id}/comments", video).contentType(MediaType.APPLICATION_JSON)
                .content("{\"content\":\"anon\"}")).andExpect(status().isUnauthorized());
        assertThat(commentCount(video)).isZero();
        assertThat(commentCount(other)).isOne();
    }

    @Test
    void favoriteIsIdempotentUnderRepeatsAndConcurrency() throws Exception {
        long video = publish("PUBLISHED");
        var start = new CountDownLatch(1);
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = new ArrayList<Future<Integer>>();
            for (int i = 0; i < 16; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    return mvc.perform(post("/api/v1/videos/{id}/favorite", video)
                            .header("Authorization", alice.bearer())).andReturn().getResponse().getStatus();
                }));
            }
            start.countDown();
            for (var future : futures) {
                assertThat(future.get(30, TimeUnit.SECONDS)).isEqualTo(200);
            }
        }
        mvc.perform(post("/api/v1/videos/{id}/favorite", video).header("Authorization", bob.bearer()))
                .andExpect(status().isOk());
        assertThat(favoriteCount(video)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM interaction_favorite WHERE video_id=?", Long.class, video))
                .isEqualTo(2);

        for (int i = 0; i < 2; i++) {
            mvc.perform(delete("/api/v1/videos/{id}/favorite", video).header("Authorization", alice.bearer()))
                    .andExpect(status().isOk());
        }
        assertThat(favoriteCount(video)).isOne();
        mvc.perform(post("/api/v1/videos/{id}/favorite", 1L).header("Authorization", alice.bearer()))
                .andExpect(status().isNotFound());

        // Every real change stamps the counter row for the worker's hot-score scan.
        assertThat(jdbc.queryForObject("SELECT count_updated_at IS NOT NULL FROM interaction_video_counter WHERE video_id=?",
                Boolean.class, video)).isTrue();
    }

    @Test
    void failedOrRepeatedChangesDoNotStampTheCounter() throws Exception {
        long video = publish("PUBLISHED");
        String id = commentId(alice, video, "hello", null);
        jdbc.update("UPDATE interaction_video_counter SET count_updated_at = '2000-01-01' WHERE video_id=?", video);
        mvc.perform(delete("/api/v1/comments/{id}", id).header("Authorization", bob.bearer()))
                .andExpect(status().isForbidden());
        mvc.perform(delete("/api/v1/videos/{id}/favorite", video).header("Authorization", bob.bearer()))
                .andExpect(status().isOk());
        assertThat(jdbc.queryForObject("SELECT YEAR(count_updated_at) FROM interaction_video_counter WHERE video_id=?",
                Integer.class, video)).isEqualTo(2000);
    }

    @Test
    void myLikesPageNewestFirstAndSkipDeletedVideos() throws Exception {
        long a = publish("PUBLISHED");
        long b = publish("PUBLISHED");
        long c = publish("PUBLISHED");
        long gone = publish("DELETED");
        long unliked = publish("PUBLISHED");
        // The worker persists likes (write-behind); here the persisted rows are inserted directly.
        insertLike(a, alice, "2026-12-20 10:00:00.000001", 1);
        insertLike(b, alice, "2026-12-20 11:00:00", 1);
        insertLike(c, alice, "2026-12-20 11:00:00", 1);
        insertLike(gone, alice, "2026-12-20 09:00:00", 1);
        insertLike(unliked, alice, "2026-12-20 12:00:00", 0);
        insertLike(a, bob, "2026-12-20 13:00:00", 1);

        String first = page(alice, "/api/v1/users/me/likes?size=2");
        // Same timestamp: higher video id first.
        assertThat(JsonPath.<List<String>>read(first, "$.data.items[*].videoId"))
                .containsExactly(Long.toString(c), Long.toString(b));
        assertThat(JsonPath.<String>read(first, "$.data.items[0].likedAt")).isEqualTo("2026-12-20T11:00:00Z");
        assertThat(JsonPath.<String>read(first, "$.data.items[0].coverUrl")).startsWith("https://example.test/");
        String second = page(alice, "/api/v1/users/me/likes?size=2&cursor={c}",
                JsonPath.<String>read(first, "$.data.nextCursor"));
        // The deleted video's row still advances the cursor but is not shown.
        assertThat(JsonPath.<List<String>>read(second, "$.data.items[*].videoId")).containsExactly(Long.toString(a));
        assertThat(JsonPath.<Object>read(second, "$.data.nextCursor")).isNull();

        mvc.perform(get("/api/v1/users/me/likes?cursor=1_x").header("Authorization", alice.bearer()))
                .andExpect(status().isBadRequest());
        // DATETIME(6) ends at 9999-12-31 23:59:59.999999: the last valid cursor works, anything past it is 400.
        mvc.perform(get("/api/v1/users/me/likes?cursor=253402300799999999_42").header("Authorization", alice.bearer()))
                .andExpect(status().isOk());
        for (String cursor : List.of("253402300800000000_42", "9223372036854775807_42")) {
            mvc.perform(get("/api/v1/users/me/likes?cursor={c}", cursor).header("Authorization", alice.bearer()))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INTERACTION_1004"));
        }
        mvc.perform(get("/api/v1/users/me/likes")).andExpect(status().isUnauthorized());
        assertThat(JsonPath.<List<String>>read(page(bob, "/api/v1/users/me/likes"), "$.data.items[*].videoId"))
                .containsExactly(Long.toString(a));
    }

    private void insertLike(long video, TestUser user, String at, int status) {
        jdbc.update("INSERT INTO interaction_like_record VALUES (?,?,?,?,?)", video, user.accountId(),
                RedisKeys.likeShard(user.accountId()), status, at);
    }
}
