package com.streamhub.api.user;

import com.streamhub.api.TestInfrastructure;
import com.streamhub.api.support.AuthTestClient;
import com.streamhub.api.support.AuthTestClient.TestUser;
import com.streamhub.common.event.CreatorUpgradeRequested;
import com.streamhub.common.event.KafkaTopics;
import com.streamhub.common.event.UserFollowed;
import com.streamhub.common.event.UserUnfollowed;
import com.streamhub.common.messaging.EventPublisher;
import com.streamhub.common.port.FanoutMode;
import com.streamhub.common.port.FollowQuery;
import com.streamhub.user.service.FollowService;
import com.streamhub.user.service.UserEventDispatcher;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.argThat;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "streamhub.feed.fanout-threshold=2")
@AutoConfigureMockMvc
@Import(TestInfrastructure.class)
class UserIntegrationTest {
    private static final String USERS = "/api/v1/users";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private FollowQuery query;

    @Autowired
    private FollowService service;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private TransactionTemplate transactions;

    @Autowired
    private UserEventDispatcher dispatcher;

    @MockitoSpyBean
    private EventPublisher publisher;

    private AuthTestClient auth;

    @BeforeEach
    void setup() {
        auth = new AuthTestClient(mvc);
    }

    @Test
    void registrationCreatesPublicProfileAndOnlyPrincipalCanEditIt() throws Exception {
        TestUser alice = auth.registerAndLogin();
        TestUser bob = auth.registerAndLogin();
        mvc.perform(get(USERS + "/{id}", alice.accountId()).header("Authorization", bob.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.userId").value(Long.toString(alice.accountId())))
                .andExpect(jsonPath("$.data.followerCount").value(0))
                .andExpect(jsonPath("$.data.followingCount").value(0))
                .andExpect(jsonPath("$.data.email").doesNotExist());
        mvc.perform(put(USERS + "/me").header("Authorization", alice.bearer())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"nickname":"Alice","bio":"Hello","avatarUrl":"https://example.com/p.png"}
                                """))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.nickname").value("Alice"));
        mvc.perform(put(USERS + "/me").header("Authorization", bob.bearer())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"nickname\":\" \"}"))
                .andExpect(status().isBadRequest());
        mvc.perform(get(USERS + "/me").header("Authorization", alice.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.bio").value("Hello"))
                .andExpect(jsonPath("$.data.avatarUrl").value("https://example.com/p.png"));
        mvc.perform(get(USERS + "/me")).andExpect(status().isUnauthorized());
    }
    @Test
    void idempotentChangesKeepBothCountsAndEmitOneEventPerTransition() throws Exception {
        var alice = auth.registerAndLogin();
        var bob = auth.registerAndLogin();
        mvc.perform(post(USERS + "/{id}/follow", alice.accountId()).header("Authorization", alice.bearer()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("USER_1002"));
        mvc.perform(post(USERS + "/0/follow").header("Authorization", alice.bearer()))
                .andExpect(status().isNotFound());
        change(alice, bob, true);
        change(alice, bob, true);
        counts(alice, 0, 1);
        counts(bob, 1, 0);
        assertThat(query.isFollowing(alice.accountId(), bob.accountId())).isTrue();
        change(alice, bob, false);
        change(alice, bob, false);
        counts(alice, 0, 0);
        counts(bob, 0, 0);
        assertThat(query.isFollowing(alice.accountId(), bob.accountId())).isFalse();
        drained();
        var order = inOrder(publisher);
        order.verify(publisher).publish(eq(KafkaTopics.USER_FOLLOW), any(UserFollowed.class));
        order.verify(publisher).publish(eq(KafkaTopics.USER_FOLLOW), any(UserUnfollowed.class));
        verify(publisher, times(2)).publish(eq(KafkaTopics.USER_FOLLOW), any());
    }

    @Test
    void concurrentThresholdCrossingsRequestOnceAndOnlyWorkerCompletionSwitchesToPull() throws Exception {
        var author = auth.registerAndLogin();
        var alice = auth.registerAndLogin();
        var bob = auth.registerAndLogin();
        long id = author.accountId();
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var attempts = List.of(alice, alice, bob, bob).stream()
                    .map(user -> executor.submit(() -> service.follow(user.accountId(), id))).toList();
            for (var attempt : attempts) {
                attempt.get();
            }
        }
        counts(author, 2, 0);
        counts(alice, 0, 1);
        counts(bob, 0, 1);
        assertThat(query.fanoutMode(id)).isEqualTo(FanoutMode.PUSH);
        change(alice, author, false);
        change(alice, author, true);
        drained();
        verify(publisher).publish(eq(KafkaTopics.CREATOR_UPGRADE),
                argThat(e -> e instanceof CreatorUpgradeRequested upgrade
                        && upgrade.authorId() == id && upgrade.followerCount() == 2));
        assertThat(service.completeUpgrade(id)).isTrue();
        assertThat(service.completeUpgrade(id)).isFalse();
        change(bob, author, false);
        counts(author, 1, 0);
        assertThat(query.fanoutMode(id)).isEqualTo(FanoutMode.PULL);
        change(bob, author, true);
        drained();
        verify(publisher).publish(eq(KafkaTopics.CREATOR_UPGRADE), any());
    }

    @Test
    void bothListDirectionsUseExclusiveCursorsAndReturnExactSnowflakeStrings() throws Exception {
        var center = auth.registerAndLogin();
        var users = List.of(auth.registerAndLogin(), auth.registerAndLogin(), auth.registerAndLogin());
        for (var user : users.reversed()) {
            change(user, center, true);
            change(center, user, true);
        }
        var ids = users.stream().map(TestUser::accountId).sorted().toList();
        assertThat(query.followingAmong(center.accountId(), List.of(ids.getFirst(), center.accountId())))
                .containsExactly(ids.getFirst());
        for (String path : List.of("/followers", "/followings")) {
            String url = USERS + "/" + center.accountId() + path;
            mvc.perform(get(url).param("size", "2").header("Authorization", center.bearer()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.items.length()").value(2))
                    .andExpect(jsonPath("$.data.items[0]").value(ids.get(0).toString()))
                    .andExpect(jsonPath("$.data.items[1]").value(ids.get(1).toString()))
                    .andExpect(jsonPath("$.data.nextCursor").value(ids.get(1).toString()));
            mvc.perform(get(url).param("size", "2").param("cursor", ids.get(1).toString())
                            .header("Authorization", center.bearer()))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.data.items.length()").value(1))
                    .andExpect(jsonPath("$.data.items[0]").value(ids.get(2).toString()))
                    .andExpect(jsonPath("$.data.nextCursor").doesNotExist());
            mvc.perform(get(url).param("size", "0").header("Authorization", center.bearer()))
                    .andExpect(status().isBadRequest());
        }
        drained();
    }

    @Test
    void rollbackDiscardsCountsRelationshipAndPendingMessage() throws Exception {
        var alice = auth.registerAndLogin();
        var bob = auth.registerAndLogin();
        transactions.executeWithoutResult(tx -> {
            service.follow(alice.accountId(), bob.accountId());
            assertThat(pending()).isOne();
            tx.setRollbackOnly();
        });
        assertThat(pending()).isZero();
        assertThat(query.isFollowing(alice.accountId(), bob.accountId())).isFalse();
        counts(alice, 0, 0);
        counts(bob, 0, 0);
        verify(publisher, times(0)).publish(any(), any());
    }

    @Test
    @ExtendWith(OutputCaptureExtension.class)
    void brokerFailureRetainsOriginalEventAndPreventsUnfollowOvertakingIt(CapturedOutput output) throws Exception {
        var alice = auth.registerAndLogin();
        var bob = auth.registerAndLogin();
        doReturn(CompletableFuture.failedFuture(new IllegalStateException("broker unavailable")))
                .doCallRealMethod().when(publisher).publish(eq(KafkaTopics.USER_FOLLOW), any(UserFollowed.class));
        change(alice, bob, true);
        await().atMost(Duration.ofSeconds(8)).untilAsserted(() ->
                assertThat(jdbc.queryForObject("""
                        SELECT COUNT(*) FROM user_event_outbox
                        WHERE retry_at BETWEEN CURRENT_TIMESTAMP(3) AND CURRENT_TIMESTAMP(3) + INTERVAL 11 SECOND
                        """, Integer.class)).isOne());
        change(alice, bob, false);
        assertThat(pending()).isEqualTo(2);
        jdbc.update("UPDATE user_event_outbox SET retry_at = CURRENT_TIMESTAMP(3)");
        dispatcher.wakeUp();
        drained();
        assertThat(output.getAll()).contains("Will retry user event").doesNotContain("lease will expire");
        var attempts = org.mockito.ArgumentCaptor.forClass(UserFollowed.class);
        var order = inOrder(publisher);
        order.verify(publisher, times(2)).publish(eq(KafkaTopics.USER_FOLLOW), attempts.capture());
        order.verify(publisher).publish(eq(KafkaTopics.USER_FOLLOW), any(UserUnfollowed.class));
        assertThat(attempts.getAllValues().getFirst()).isEqualTo(attempts.getAllValues().getLast());
    }

    private void change(TestUser follower, TestUser author, boolean follow) throws Exception {
        String url = USERS + "/" + author.accountId() + "/follow";
        mvc.perform((follow ? post(url) : delete(url)).header("Authorization", follower.bearer()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("0000"));
    }

    private void counts(TestUser user, int followers, int following) throws Exception {
        mvc.perform(get(USERS + "/me").header("Authorization", user.bearer()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.followerCount").value(followers))
                .andExpect(jsonPath("$.data.followingCount").value(following));
    }

    private int pending() {
        return jdbc.queryForObject("SELECT COUNT(*) FROM user_event_outbox", Integer.class);
    }

    private void drained() {
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> assertThat(pending()).isZero());
    }
}
