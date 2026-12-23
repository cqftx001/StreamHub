package com.streamhub.api.messaging;

import com.streamhub.api.TestInfrastructure;
import com.streamhub.api.support.AuthTestClient;
import com.streamhub.common.event.KafkaTopics;
import com.streamhub.common.event.UserFollowed;
import com.streamhub.common.event.UserUnfollowed;
import com.streamhub.common.event.VideoPublished;
import com.streamhub.common.messaging.EventPublisher;
import org.apache.kafka.clients.admin.AdminClient;
import org.apache.kafka.clients.admin.TopicDescription;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.header.Header;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.core.KafkaAdmin;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.kafka.support.KafkaHeaders;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Proves the shared Kafka contract end to end on a real broker: the api declares every topic, a published
 * event arrives as its own type with its partition key, and a record that keeps failing goes to the DLQ.
 * The listeners here use the same auto-configured container factory and deserializer as worker and
 * transcoder.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({TestInfrastructure.class, KafkaContractIntegrationTest.Listeners.class})
class KafkaContractIntegrationTest {

    @Autowired
    private EventPublisher publisher;

    @Autowired
    private KafkaAdmin kafkaAdmin;

    @Autowired
    private Listeners listeners;

    @Autowired
    private MockMvc mockMvc;

    @Test
    void apiDeclaresEveryTopicAndItsDeadLetterTopic() throws Exception {
        List<String> expected = new ArrayList<>();
        for (String topic : KafkaTopics.ALL) {
            expected.add(topic);
            expected.add(KafkaTopics.dlq(topic));
        }
        try (AdminClient admin = AdminClient.create(kafkaAdmin.getConfigurationProperties())) {
            Map<String, TopicDescription> topics = admin.describeTopics(expected).allTopicNames().get(30, TimeUnit.SECONDS);
            assertThat(topics.keySet()).containsExactlyInAnyOrderElementsOf(expected);
            assertThat(topics.get(KafkaTopics.INTERACTION_LIKE).partitions()).hasSize(6);
        }
    }

    @Test
    void publishedEventArrivesWithItsTypeAndKey() throws Exception {
        Instant publishedAt = Instant.now().truncatedTo(ChronoUnit.MILLIS);
        VideoPublished sent = VideoPublished.of(4242L, 7L, publishedAt);

        publisher.publish(KafkaTopics.VIDEO_PUBLISHED, sent).get(30, TimeUnit.SECONDS);

        ConsumerRecord<String, Object> received = awaitRecord(listeners.published, sent.eventId());
        assertThat(received.key()).isEqualTo("4242");
        assertThat(received.value()).isInstanceOf(VideoPublished.class).isEqualTo(sent);
    }

    @Test
    void followAndUnfollowShareOneTopicAndStayInOrder() throws Exception {
        long follower = 900L + (System.nanoTime() & 0xFFFF);
        UserFollowed followed = UserFollowed.of(follower, 1L, Instant.now());
        UserUnfollowed unfollowed = UserUnfollowed.of(follower, 1L, Instant.now());

        publisher.publish(KafkaTopics.USER_FOLLOW, followed).get(30, TimeUnit.SECONDS);
        publisher.publish(KafkaTopics.USER_FOLLOW, unfollowed).get(30, TimeUnit.SECONDS);

        ConsumerRecord<String, Object> first = awaitRecord(listeners.follow, followed.eventId());
        ConsumerRecord<String, Object> second = awaitRecord(listeners.follow, unfollowed.eventId());
        assertThat(first.value()).isInstanceOf(UserFollowed.class);
        assertThat(second.value()).isInstanceOf(UserUnfollowed.class);
        assertThat(second.partition()).isEqualTo(first.partition());
        assertThat(second.offset()).isGreaterThan(first.offset());
    }

    @Test
    void recordThatKeepsFailingGoesToDeadLetterTopicAfterRetries() throws Exception {
        VideoPublished poison = VideoPublished.of(Listeners.FAILING_VIDEO_ID, 7L, Instant.now());
        int attemptsBefore = listeners.failingAttempts.get();

        publisher.publish(KafkaTopics.VIDEO_DELETED, poison).get(30, TimeUnit.SECONDS);

        ConsumerRecord<String, Object> dead = awaitRecord(listeners.deadLetters, poison.eventId());
        assertThat(dead.topic()).isEqualTo(KafkaTopics.dlq(KafkaTopics.VIDEO_DELETED));
        assertThat(dead.value()).isEqualTo(poison);
        Header cause = dead.headers().lastHeader(KafkaHeaders.DLT_EXCEPTION_MESSAGE);
        assertThat(cause).isNotNull();
        assertThat(new String(cause.value())).contains("simulated failure");
        // 1 delivery + 3 retries (streamhub.kafka.retry-attempts default).
        assertThat(listeners.failingAttempts.get() - attemptsBefore).isEqualTo(4);
    }

    @Test
    void authTestClientGivesAWorkingLogin() throws Exception {
        AuthTestClient.TestUser user = new AuthTestClient(mockMvc).registerAndLogin();
        assertThat(user.accountId()).isPositive();
        assertThat(user.refreshToken()).isNotBlank();
        mockMvc.perform(get("/api/v1/auth/me").header("Authorization", user.bearer()))
                .andExpect(status().isOk());
    }

    private static ConsumerRecord<String, Object> awaitRecord(BlockingQueue<ConsumerRecord<String, Object>> queue,
                                                              String eventId) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(60);
        while (System.nanoTime() < deadline) {
            ConsumerRecord<String, Object> record = queue.poll(1, TimeUnit.SECONDS);
            if (record != null && record.value() instanceof com.streamhub.common.event.DomainEvent event
                    && event.eventId().equals(eventId)) {
                return record;
            }
        }
        throw new AssertionError("No record with eventId " + eventId + " within 60s");
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Listeners {

        static final long FAILING_VIDEO_ID = -1L;

        final BlockingQueue<ConsumerRecord<String, Object>> published = new LinkedBlockingQueue<>();
        final BlockingQueue<ConsumerRecord<String, Object>> follow = new LinkedBlockingQueue<>();
        final BlockingQueue<ConsumerRecord<String, Object>> deadLetters = new LinkedBlockingQueue<>();
        final AtomicInteger failingAttempts = new AtomicInteger();

        @KafkaListener(topics = KafkaTopics.VIDEO_PUBLISHED, groupId = "test-contract-published")
        void onPublished(ConsumerRecord<String, Object> record, Acknowledgment ack) {
            published.add(record);
            ack.acknowledge();
        }

        @KafkaListener(topics = KafkaTopics.USER_FOLLOW, groupId = "test-contract-follow")
        void onFollow(ConsumerRecord<String, Object> record, Acknowledgment ack) {
            follow.add(record);
            ack.acknowledge();
        }

        @KafkaListener(topics = KafkaTopics.VIDEO_DELETED, groupId = "test-contract-failing")
        void alwaysFails(ConsumerRecord<String, Object> record, Acknowledgment ack) {
            if (record.value() instanceof VideoPublished event && event.videoId() == FAILING_VIDEO_ID) {
                failingAttempts.incrementAndGet();
                throw new IllegalStateException("simulated failure");
            }
            ack.acknowledge();
        }

        @KafkaListener(topics = KafkaTopics.VIDEO_DELETED + KafkaTopics.DLQ_SUFFIX, groupId = "test-contract-dlq")
        void onDeadLetter(ConsumerRecord<String, Object> record, Acknowledgment ack) {
            deadLetters.add(record);
            ack.acknowledge();
        }
    }
}
