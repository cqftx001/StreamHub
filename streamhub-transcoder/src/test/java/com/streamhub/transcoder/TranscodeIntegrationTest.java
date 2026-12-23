package com.streamhub.transcoder;

import com.streamhub.common.event.KafkaTopics;
import com.streamhub.common.event.VideoPublished;
import com.streamhub.common.event.VideoUploaded;
import com.streamhub.common.messaging.EventPublisher;
import com.streamhub.transcoder.service.Ffmpeg;
import com.streamhub.transcoder.service.MediaProcessor;
import com.streamhub.transcoder.service.PublicationService;
import com.streamhub.transcoder.service.TranscodeListener;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.AdminClientConfig;
import org.apache.kafka.common.TopicPartition;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.listener.ConcurrentMessageListenerContainer;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.test.context.jdbc.Sql;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.kafka.KafkaContainer;
import org.testcontainers.mysql.MySQLContainer;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.services.s3.S3Client;

import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Semaphore;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.NONE, properties = {
        "spring.kafka.listener.poll-timeout=200ms", "spring.kafka.consumer.properties[max.poll.interval.ms]=5000",
        "streamhub.kafka.declare-topics=true", "streamhub.kafka.partitions=2",
        "streamhub.transcoder.max-concurrency=1", "streamhub.transcoder.ffmpeg-timeout=30s"})
@Import(TranscodeIntegrationTest.Probe.class)
@Sql(scripts = "/db/migration/video/V3001__create_video_tables.sql", executionPhase = Sql.ExecutionPhase.BEFORE_TEST_CLASS)
class TranscodeIntegrationTest {
    private static final String SECRET = UUID.randomUUID().toString();
    private static final MySQLContainer DB = new MySQLContainer("mysql:8.4");
    private static final KafkaContainer KAFKA = new KafkaContainer("apache/kafka:4.1.0");
    private static final GenericContainer<?> STORAGE = new GenericContainer<>("rustfs/rustfs:1.1.0")
            .withEnv("RUSTFS_ACCESS_KEY", "integration").withEnv("RUSTFS_SECRET_KEY", SECRET)
            .withExposedPorts(9000).waitingFor(Wait.forHttp("/health").forStatusCode(200));

    @DynamicPropertySource
    static void infra(DynamicPropertyRegistry registry) throws Exception {
        MediaTools.prepare();
        DB.start();
        KAFKA.start();
        STORAGE.start();
        System.setProperty("aws.accessKeyId", "integration");
        System.setProperty("aws.secretAccessKey", SECRET);
        registry.add("spring.datasource.url", DB::getJdbcUrl);
        registry.add("spring.datasource.username", DB::getUsername);
        registry.add("spring.datasource.password", DB::getPassword);
        registry.add("spring.kafka.bootstrap-servers", KAFKA::getBootstrapServers);
        registry.add("streamhub.storage.endpoint", () -> "http://" + STORAGE.getHost() + ":" + STORAGE.getMappedPort(9000));
        registry.add("streamhub.transcoder.executable", () -> MediaTools.ffmpeg);
        registry.add("streamhub.transcoder.probe", () -> MediaTools.ffprobe);
    }

    @Autowired JdbcTemplate jdbc;
    @Autowired EventPublisher publisher;
    @Autowired KafkaTemplate<Object, Object> kafka;
    @Autowired KafkaListenerEndpointRegistry registry;
    @Autowired Semaphore slots;
    @Autowired S3Client storage;
    @Autowired Probe probe;
    @Autowired PublicationService publications;
    @MockitoSpyBean Ffmpeg ffmpeg;
    @MockitoSpyBean MediaProcessor processor;

    @BeforeEach
    void prepareInfrastructure() {
        // On cold startup one consumer can own both partitions until its peer joins. Do not
        // start a blocked job on an assignment that is about to be revoked.
        var listeners = (ConcurrentMessageListenerContainer<?, ?>)
                registry.getListenerContainer(TranscodeListener.LISTENER_ID);
        assertThat(listeners).isNotNull();
        await().atMost(Duration.ofSeconds(30)).untilAsserted(() -> {
            assertThat(listeners.getContainers()).hasSize(2).allSatisfy(child ->
                    assertThat(child.getAssignedPartitions()).hasSize(1));
            assertThat(listeners.getAssignedPartitions()).containsExactlyInAnyOrder(
                    new TopicPartition(KafkaTopics.VIDEO_UPLOADED, 0),
                    new TopicPartition(KafkaTopics.VIDEO_UPLOADED, 1));
        });
        if (storage.listBuckets().buckets().isEmpty()) {
            storage.createBucket(b -> b.bucket("streamhub"));
        }
    }

    @Test
    void transcodesOncePublishesAfterCommitAndReusesVerifiedMedia(@TempDir Path dir) throws Exception {
        Path sample = dir.resolve("sample.mp4");
        MediaTools.run(MediaTools.ffmpeg, "-loglevel", "error", "-f", "lavfi", "-i",
                "testsrc2=size=320x180:rate=24", "-t", "3", "-c:v", "libx264", sample.toString());
        byte[] bytes = Files.readAllBytes(sample);
        VideoUploaded first = prepare(11, "src.mp4", bytes);
        publisher.publish(KafkaTopics.VIDEO_UPLOADED, first).get(10, TimeUnit.SECONDS);
        publisher.publish(KafkaTopics.VIDEO_UPLOADED, first).get(10, TimeUnit.SECONDS);
        VideoPublished published = probe.published.poll(30, TimeUnit.SECONDS);
        assertThat(published).isNotNull();
        assertThat(published.videoId()).isEqualTo(11);
        assertThat(status(11)).isEqualTo("PUBLISHED");
        assertThat(jdbc.queryForObject("SELECT duration_seconds FROM video_media_file WHERE object_key='src.mp4'",
                Integer.class)).isEqualTo(3);
        for (String file : new String[]{"playback.mp4", "cover.jpg"}) {
            assertThat(storage.headObject(b -> b.bucket("streamhub").key("processed/11/" + file)).contentLength())
                    .isPositive();
        }
        VideoUploaded reused = prepare(12, "src.mp4", bytes);
        publisher.publish(KafkaTopics.VIDEO_UPLOADED, reused).get(10, TimeUnit.SECONDS);
        VideoPublished second = probe.published.poll(15, TimeUnit.SECONDS);
        assertThat(second).isNotNull();
        assertThat(second.videoId()).isEqualTo(12);
        assertThat(status(12)).isEqualTo("PUBLISHED");
        verify(ffmpeg, times(1)).encode(any());
        jdbc.update("UPDATE video_info SET next_dispatch_at = NOW() WHERE id = 11");
        publications.recover();
        assertThat(probe.published.poll(10, TimeUnit.SECONDS)).isEqualTo(published);
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM video_info WHERE id=11 AND next_dispatch_at IS NULL",
                Integer.class)).isOne();
    }

    @Test
    void corruptMediaEntersDlqAfterSingleAttemptAndBecomesFailed() throws Exception {
        var event = prepare(21, "broken.mp4", new byte[]{1, 2, 3});
        publisher.publish(KafkaTopics.VIDEO_UPLOADED, event).get(10, TimeUnit.SECONDS);
        var dead = probe.dead.poll(30, TimeUnit.SECONDS);
        assertThat(dead).isNotNull();
        assertThat(dead.eventId()).isEqualTo(event.eventId());
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(status(21)).isEqualTo("FAILED"));
        verify(ffmpeg, times(1)).encode(any());
    }

    @Test
    void mismatchedDigestCannotPopulateMediaCatalogueOrReachEncoder() throws Exception {
        var event = prepare(31, "wrong-digest.mp4", new byte[]{4, 5, 6});
        String claimed = "00000000000000000000000000000000";
        jdbc.update("UPDATE video_info SET md5=? WHERE id=31", claimed);
        publisher.publish(KafkaTopics.VIDEO_UPLOADED, event).get(10, TimeUnit.SECONDS);
        var dead = probe.dead.poll(30, TimeUnit.SECONDS);
        assertThat(dead).isNotNull();
        assertThat(dead.videoId()).isEqualTo(31);
        await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> assertThat(status(31)).isEqualTo("FAILED"));
        verify(ffmpeg, never()).encode(any());
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM video_media_file WHERE md5=?", Integer.class, claimed))
                .isZero();
    }

    @Test
    void unavailableSourceRemainsRecoverableWithOriginalEvent(@TempDir Path dir) throws Exception {
        Path input = dir.resolve("recovered.mp4");
        MediaTools.run(MediaTools.ffmpeg, "-loglevel", "error", "-f", "lavfi", "-i",
                "testsrc2=size=256x144:rate=15", "-t", "1", "-c:v", "libx264", input.toString());
        byte[] bytes = Files.readAllBytes(input);
        var event = prepare(41, "recover.mp4", bytes);
        jdbc.update("UPDATE video_info SET next_dispatch_at = NOW() WHERE id = 41");
        storage.deleteObject(b -> b.bucket("streamhub").key(event.objectKey()));
        publisher.publish(KafkaTopics.VIDEO_UPLOADED, event).get(10, TimeUnit.SECONDS);
        await().atMost(Duration.ofSeconds(15)).untilAsserted(() -> {
            verify(processor).process(any());
            assertThat(jdbc.queryForObject("""
                    SELECT COUNT(*) FROM video_info WHERE id=41 AND event_id=? AND status='TRANSCODING'
                    AND lease_token IS NULL AND next_dispatch_at <= NOW(3)
                    """, Integer.class, event.eventId())).isOne();
        });
        assertThat(probe.dead).isEmpty();
        verify(ffmpeg, never()).encode(any());
        storage.putObject(b -> b.bucket("streamhub").key(event.objectKey()), RequestBody.fromBytes(bytes));
        // UploadIntegrationTest checks the scanner's query and unchanged event ID on this path.
        publisher.publish(KafkaTopics.VIDEO_UPLOADED, event).get(10, TimeUnit.SECONDS);
        var published = probe.published.poll(15, TimeUnit.SECONDS);
        assertThat(published).isNotNull();
        assertThat(published.videoId()).isEqualTo(41);
        assertThat(status(41)).isEqualTo("PUBLISHED");
        verify(ffmpeg).encode(any());
        verify(processor, times(2)).process(any());
    }

    @Test
    void pausedWorkersKeepPollingAndCommitOnlyAfterCompletion(@TempDir Path dir) throws Exception {
        Path input = dir.resolve("async.mp4");
        MediaTools.run(MediaTools.ffmpeg, "-loglevel", "error", "-f", "lavfi", "-i",
                "testsrc2=size=160x120:rate=12", "-t", "2", "-c:v", "libx264", input.toString());
        byte[] bytes = Files.readAllBytes(input);
        var first = prepare(61, "partition-zero.mp4", bytes);
        var second = prepare(62, "partition-one.mp4", bytes);
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        doAnswer(call -> {
            started.countDown();
            if (!release.await(25, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Test worker timed out");
            }
            return call.callRealMethod();
        }).when(ffmpeg).encode(any());

        String topic = KafkaTopics.VIDEO_UPLOADED;
        var container = registry.getListenerContainer(TranscodeListener.LISTENER_ID);
        assertThat(container).isNotNull();
        var tp = new TopicPartition(topic, 0);
        try (Admin admin = Admin.create(Map.of(AdminClientConfig.BOOTSTRAP_SERVERS_CONFIG, KAFKA.getBootstrapServers()))) {
            long offset;
            try {
                offset = kafka.send(topic, 0, first.partitionKey(), first).get(10, TimeUnit.SECONDS)
                        .getRecordMetadata().offset();
                assertThat(started.await(10, TimeUnit.SECONDS)).isTrue();
                kafka.send(topic, 1, second.partitionKey(), second).get(10, TimeUnit.SECONDS);
                await().atMost(Duration.ofSeconds(8)).untilAsserted(() -> {
                    var child = container.getContainerFor(topic, 0);
                    assertThat(child).isNotSameAs(container.getContainerFor(topic, 1));
                    assertThat(slots.hasQueuedThreads()).isTrue();
                    assertThat(child.isPartitionPauseRequested(tp)).isTrue();
                    assertThat(child.isPartitionPaused(tp)).isTrue();
                });
                // Hold the encoders longer than max.poll.interval.ms. The poll threads must remain active.
                assertThat(release.await(6, TimeUnit.SECONDS)).isFalse();
                assertThat(container.getContainerFor(topic, 0).isPartitionPaused(tp)).isTrue();
                assertThat(slots.availablePermits()).isZero();
                assertThat(slots.hasQueuedThreads()).isTrue();
                verify(ffmpeg, times(1)).encode(any());
                var committed = admin.listConsumerGroupOffsets(container.getGroupId())
                        .partitionsToOffsetAndMetadata().get(5, TimeUnit.SECONDS).get(tp);
                assertThat(committed == null || committed.offset() <= offset).isTrue();
            } finally {
                release.countDown();
            }
            for (int i = 0; i < 2; i++) {
                var published = probe.published.poll(15, TimeUnit.SECONDS);
                assertThat(published).isNotNull();
                assertThat(published.videoId()).isIn(61L, 62L);
            }
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() -> {
                assertThat(status(61)).isEqualTo("PUBLISHED");
                assertThat(status(62)).isEqualTo("PUBLISHED");
                assertThat(container.getContainerFor(topic, 0).isPartitionPauseRequested(tp)).isFalse();
                assertThat(container.getContainerFor(topic, 0).isPartitionPaused(tp)).isFalse();
                assertThat(slots.availablePermits()).isOne();
                var committed = admin.listConsumerGroupOffsets(container.getGroupId())
                        .partitionsToOffsetAndMetadata().get(5, TimeUnit.SECONDS).get(tp);
                assertThat(committed).isNotNull();
                assertThat(committed.offset()).isEqualTo(offset + 1);
            });
        }
    }

    private String status(long id) {
        return jdbc.queryForObject("SELECT status FROM video_info WHERE id=?", String.class, id);
    }

    private VideoUploaded prepare(long id, String key, byte[] bytes) throws Exception {
        storage.putObject(b -> b.bucket("streamhub").key(key), RequestBody.fromBytes(bytes));
        var event = VideoUploaded.of(id, 42, key, Instant.now());
        var md5 = HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(bytes));
        jdbc.update("""
                INSERT INTO video_info (id, author_id, title, md5, size_bytes, object_key, status, event_id)
                VALUES (?,42,'demo',?,?,?,'TRANSCODING',?)
                """, id, md5, bytes.length, key, event.eventId());
        return event;
    }

    @TestConfiguration(proxyBeanMethods = false)
    static class Probe {
        final BlockingQueue<VideoPublished> published = new LinkedBlockingQueue<>();
        final BlockingQueue<VideoUploaded> dead = new LinkedBlockingQueue<>();

        @KafkaListener(topics = KafkaTopics.VIDEO_PUBLISHED, groupId = "probe-publication")
        void published(VideoPublished event, Acknowledgment ack) {
            published.add(event);
            ack.acknowledge();
        }

        @KafkaListener(topics = KafkaTopics.VIDEO_UPLOADED + KafkaTopics.DLQ_SUFFIX, groupId = "probe-failure")
        void dead(VideoUploaded event, Acknowledgment ack) {
            dead.add(event);
            ack.acknowledge();
        }
    }
}
