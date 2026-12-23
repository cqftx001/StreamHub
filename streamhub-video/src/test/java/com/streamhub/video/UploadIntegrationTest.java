package com.streamhub.video;

import com.streamhub.common.event.KafkaTopics;
import com.streamhub.common.event.VideoUploaded;
import com.streamhub.common.messaging.EventPublisher;
import com.streamhub.video.dto.CompleteUpload;
import com.streamhub.video.dto.InitUpload;
import com.streamhub.video.error.VideoException;
import com.streamhub.video.service.UploadDispatcher;
import com.streamhub.video.service.UploadService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.autoconfigure.SpringBootApplication;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.wait.strategy.Wait;
import org.testcontainers.mysql.MySQLContainer;
import software.amazon.awssdk.services.s3.S3Client;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@SpringBootTest(classes = UploadIntegrationTest.App.class)
class UploadIntegrationTest {
    @SpringBootApplication
    static class App {
    }

    private static final String SECRET = UUID.randomUUID().toString();
    private static final GenericContainer<?> REDIS = new GenericContainer<>("redis:7.4").withExposedPorts(6379);
    private static final GenericContainer<?> STORAGE = new GenericContainer<>("rustfs/rustfs:1.1.0")
            .withEnv("RUSTFS_ACCESS_KEY", "integration").withEnv("RUSTFS_SECRET_KEY", SECRET)
            .withExposedPorts(9000).waitingFor(Wait.forHttp("/health").forStatusCode(200));
    private static final MySQLContainer DB = new MySQLContainer("mysql:8.4");

    @DynamicPropertySource
    static void infra(DynamicPropertyRegistry registry) {
        DB.start();
        REDIS.start();
        registry.add("spring.data.redis.host", REDIS::getHost);
        registry.add("spring.data.redis.port", () -> REDIS.getMappedPort(6379));
        STORAGE.start();
        System.setProperty("aws.accessKeyId", "integration");
        System.setProperty("aws.secretAccessKey", SECRET);
        registry.add("spring.datasource.url", DB::getJdbcUrl);
        registry.add("spring.datasource.username", DB::getUsername);
        registry.add("spring.datasource.password", DB::getPassword);
        registry.add("streamhub.storage.endpoint", () -> "http://" + STORAGE.getHost() + ":" + STORAGE.getMappedPort(9000));
    }

    @Autowired UploadService uploads;
    @Autowired UploadDispatcher dispatcher;
    @Autowired JdbcTemplate jdbc;
    @Autowired S3Client s3;
    @MockitoBean EventPublisher publisher;

    @BeforeEach
    void prepare() {
        if (s3.listBuckets().buckets().isEmpty()) {
            s3.createBucket(b -> b.bucket("streamhub"));
        }
        when(publisher.publish(any(), any())).thenReturn(CompletableFuture.completedFuture(null));
    }

    @Test
    void uploadTwoSignedPartsCompleteOnceAndRecoverStalledEvent() throws Exception {
        byte[] bytes = new byte[8 * 1024 * 1024 + 123];
        String md5 = HexFormat.of().formatHex(MessageDigest.getInstance("MD5").digest(bytes));
        var plan = uploads.init(11, new InitUpload(md5, bytes.length, "demo"));
        long id = Long.parseLong(plan.videoId());
        assertThat(plan.partUrls()).hasSize(2);
        assertThat(uploads.status(11, id).status()).isEqualTo("UPLOADING");
        var parts = new ArrayList<CompleteUpload.Part>();
        try (var client = HttpClient.newHttpClient()) {
            for (int i = 0; i < plan.partUrls().size(); i++) {
                int offset = (int) (i * plan.partSize());
                var body = Arrays.copyOfRange(bytes, offset, Math.min(bytes.length, offset + (int) plan.partSize()));
                var put = HttpRequest.newBuilder(URI.create(plan.partUrls().get(i)))
                        .PUT(HttpRequest.BodyPublishers.ofByteArray(body)).build();
                var response = client.send(put, HttpResponse.BodyHandlers.ofString());
                assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
                parts.add(new CompleteUpload.Part(i + 1, response.headers().firstValue("etag").orElseThrow()));
            }
        }
        var command = new CompleteUpload(id, plan.uploadId(), parts);
        assertThatThrownBy(() -> uploads.complete(12, command)).isInstanceOf(VideoException.class);
        assertThatThrownBy(() -> uploads.status(12, id)).isInstanceOf(VideoException.class);
        assertThatThrownBy(() -> uploads.complete(11, new CompleteUpload(id, "other", parts)))
                .isInstanceOf(VideoException.class);
        assertThatThrownBy(() -> uploads.complete(11, new CompleteUpload(id, plan.uploadId(), parts.reversed())))
                .isInstanceOf(VideoException.class);
        assertThat(uploads.complete(11, command).status()).isEqualTo("TRANSCODING");
        uploads.complete(11, command);
        var sent = ArgumentCaptor.forClass(VideoUploaded.class);
        verify(publisher).publish(eq(KafkaTopics.VIDEO_UPLOADED), sent.capture());
        assertThat(sent.getValue().videoId()).isEqualTo(id);
        assertThat(s3.headObject(b -> b.bucket("streamhub").key(sent.getValue().objectKey())).contentLength())
                .isEqualTo(bytes.length);
        jdbc.update("UPDATE video_info SET next_dispatch_at = NOW() WHERE id = ?", id);
        dispatcher.recover();
        dispatcher.recover();
        var deliveries = ArgumentCaptor.forClass(VideoUploaded.class);
        verify(publisher, times(2)).publish(eq(KafkaTopics.VIDEO_UPLOADED), deliveries.capture());
        assertThat(deliveries.getAllValues()).containsExactly(sent.getValue(), sent.getValue());
    }

    @Test
    void verifiedMediaSkipsUploadButGetsItsOwnVideoAndEvent() {
        String md5 = "0123456789abcdef0123456789abcdef";
        jdbc.update("INSERT INTO video_media_file VALUES (?, 100, 'src', 'play', 'cover', 1)", md5);
        var plan = uploads.init(42, new InitUpload(md5, 100, "reuse"));
        assertThat(plan.instant()).isTrue();
        assertThat(plan.partUrls()).isEmpty();
        assertThat(plan.uploadId()).isNull();
        assertThat(uploads.status(42, Long.parseLong(plan.videoId())).status()).isEqualTo("TRANSCODING");
        var sent = ArgumentCaptor.forClass(VideoUploaded.class);
        verify(publisher).publish(eq(KafkaTopics.VIDEO_UPLOADED), sent.capture());
        assertThat(sent.getValue().objectKey()).isEqualTo("src");
        assertThat(sent.getValue().authorId()).isEqualTo(42);
    }
}
