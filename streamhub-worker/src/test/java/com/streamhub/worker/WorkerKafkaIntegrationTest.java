package com.streamhub.worker;

import com.streamhub.common.event.KafkaTopics;
import com.streamhub.common.event.LikeChanged;
import com.streamhub.common.messaging.EventPublisher;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.support.Acknowledgment;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * The worker application starts with the shared Kafka setup and its listeners receive typed events.
 * The worker does not declare topics (only the api does), so the broker's auto-creation creates the
 * topic here.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE)
@Import({WorkerTestInfrastructure.class, WorkerKafkaIntegrationTest.Probe.class})
class WorkerKafkaIntegrationTest {

    @Autowired
    private EventPublisher publisher;

    @Autowired
    private Probe probe;

    @Test
    void workerListenerReceivesTypedEvent() throws Exception {
        LikeChanged sent = LikeChanged.like(77L, 5L, Instant.now().truncatedTo(ChronoUnit.MILLIS));

        publisher.publish(KafkaTopics.INTERACTION_LIKE, sent).get(30, TimeUnit.SECONDS);

        ConsumerRecord<String, Object> received = probe.records.poll(60, TimeUnit.SECONDS);
        assertThat(received).isNotNull();
        assertThat(received.key()).isEqualTo("77");
        assertThat(received.value()).isInstanceOf(LikeChanged.class).isEqualTo(sent);
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Probe {

        final BlockingQueue<ConsumerRecord<String, Object>> records = new LinkedBlockingQueue<>();

        @KafkaListener(topics = KafkaTopics.INTERACTION_LIKE, groupId = "test-worker-probe")
        void onLike(ConsumerRecord<String, Object> record, Acknowledgment ack) {
            records.add(record);
            ack.acknowledge();
        }
    }
}
