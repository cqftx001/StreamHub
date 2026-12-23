package com.streamhub.common.event;

import org.apache.kafka.common.header.internals.RecordHeaders;
import org.junit.jupiter.api.Test;
import org.springframework.kafka.support.serializer.JacksonJsonDeserializer;
import org.springframework.kafka.support.serializer.JacksonJsonSerializer;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Every event survives the same serializer pair the services use, and keeps its partition key. */
class EventSerializationTest {

    private static final Instant AT = Instant.parse("2026-12-20T23:00:00.123Z");

    @Test
    void everyEventRoundTripsWithTypeHeader() {
        List<DomainEvent> events = List.of(
                VideoUploaded.of(1, 2, "raw/1.mp4", AT),
                VideoPublished.of(1, 2, AT),
                VideoDeleted.of(1, 2, AT),
                UserFollowed.of(3, 2, AT),
                UserUnfollowed.of(3, 2, AT),
                CreatorUpgradeRequested.of(2, 10_000, AT),
                LikeChanged.like(1, 3, AT),
                LikeChanged.unlike(1, 3, AT),
                BehaviorEvent.of(1, 3, BehaviorType.DWELL, 4_500, AT));

        try (JacksonJsonSerializer<Object> serializer = new JacksonJsonSerializer<>();
             JacksonJsonDeserializer<Object> deserializer = new JacksonJsonDeserializer<>()) {
            deserializer.configure(Map.of(JacksonJsonDeserializer.TRUSTED_PACKAGES, "com.streamhub.common.event"), false);
            for (DomainEvent event : events) {
                RecordHeaders headers = new RecordHeaders();
                byte[] bytes = serializer.serialize("t", headers, event);
                Object back = deserializer.deserialize("t", headers, bytes);
                assertThat(back).isEqualTo(event);
                assertThat(((DomainEvent) back).occurredAt()).isEqualTo(AT);
            }
        }
    }

    @Test
    void partitionKeysKeepRelatedEventsTogether() {
        assertThat(LikeChanged.like(10, 3, AT).partitionKey()).isEqualTo("10");
        assertThat(BehaviorEvent.of(10, 3, BehaviorType.PLAY, 0, AT).partitionKey()).isEqualTo("10");
        // Follow and unfollow of the same follower share a key, so they stay ordered.
        assertThat(UserFollowed.of(3, 7, AT).partitionKey()).isEqualTo(UserUnfollowed.of(3, 8, AT).partitionKey());
        assertThat(CreatorUpgradeRequested.of(7, 1, AT).partitionKey()).isEqualTo("7");
    }

    @Test
    void likeDeltaMustBeOneStep() {
        assertThatThrownBy(() -> new LikeChanged("id", 1, 1, 2, AT)).isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void topicsAndDeadLetterNames() {
        assertThat(KafkaTopics.ALL).doesNotHaveDuplicates().hasSize(7);
        assertThat(KafkaTopics.dlq(KafkaTopics.INTERACTION_LIKE)).isEqualTo("interaction.like.DLQ");
    }
}
