package com.streamhub.worker.feed;

import com.streamhub.common.event.CreatorUpgradeRequested;
import com.streamhub.common.event.KafkaTopics;
import com.streamhub.common.event.UserFollowed;
import com.streamhub.common.event.UserUnfollowed;
import com.streamhub.common.event.VideoDeleted;
import com.streamhub.common.event.VideoPublished;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Kafka entry points of flow ①. Each concern has its own consumer group, so a long upgrade never holds up
 * publish fan-out. Offsets are acknowledged only after the Redis and MySQL work succeeded; failures go
 * through the shared retry policy and then {@code <topic>.DLQ}.
 */
@Component
@EnableScheduling
public class FeedWorker {
    static final String FANOUT = "feed-fanout";
    static final String DELETION = "feed-deletion";
    static final String FOLLOW = "feed-follow";
    static final String UPGRADE = "feed-upgrade";
    private static final List<String> LISTENERS = List.of(FANOUT, DELETION, FOLLOW, UPGRADE);

    private final FeedFanoutService fanout;
    private final JdbcTemplate jdbc;
    private final KafkaListenerEndpointRegistry listeners;

    public FeedWorker(FeedFanoutService fanout, JdbcTemplate jdbc, KafkaListenerEndpointRegistry listeners) {
        this.fanout = fanout;
        this.jdbc = jdbc;
        this.listeners = listeners;
    }

    // Only the API runs Flyway. Reading followers before user tables exist would dead-letter valid events.
    @Scheduled(fixedDelay = 10000)
    public void startWhenReady() {
        if (LISTENERS.stream().map(listeners::getListenerContainer).allMatch(c -> c == null || c.isRunning())
                || !userTablesExist()) {
            return;
        }
        for (String id : LISTENERS) {
            var container = listeners.getListenerContainer(id);
            if (container != null && !container.isRunning()) {
                container.start();
            }
        }
    }

    private boolean userTablesExist() {
        Boolean ready = jdbc.queryForObject("""
                SELECT COUNT(*) = 2 FROM information_schema.tables WHERE table_schema = DATABASE()
                  AND table_name IN ('user_follow', 'user_stat')
                """, Boolean.class);
        return Boolean.TRUE.equals(ready);
    }

    @KafkaListener(id = FANOUT, groupId = "streamhub-feed-fanout", autoStartup = "false",
            topics = KafkaTopics.VIDEO_PUBLISHED)
    public void onPublished(VideoPublished event, Acknowledgment ack) {
        fanout.published(event);
        ack.acknowledge();
    }

    @KafkaListener(id = DELETION, groupId = "streamhub-feed-deletion", autoStartup = "false",
            topics = KafkaTopics.VIDEO_DELETED)
    public void onDeleted(VideoDeleted event, Acknowledgment ack) {
        fanout.deleted(event);
        ack.acknowledge();
    }

    // One topic carries both follow and unfollow, keyed by follower, so one user's actions stay in order.
    @KafkaListener(id = FOLLOW, groupId = "streamhub-feed-follow", autoStartup = "false",
            topics = KafkaTopics.USER_FOLLOW)
    public void onFollow(ConsumerRecord<String, Object> record, Acknowledgment ack) {
        switch (record.value()) {
            case UserFollowed followed -> fanout.followed(followed);
            case UserUnfollowed unfollowed -> fanout.unfollowed(unfollowed);
            default -> throw new IllegalArgumentException("Unexpected event on " + KafkaTopics.USER_FOLLOW);
        }
        ack.acknowledge();
    }

    @KafkaListener(id = UPGRADE, groupId = "streamhub-feed-upgrade", autoStartup = "false",
            topics = KafkaTopics.CREATOR_UPGRADE)
    public void onUpgrade(CreatorUpgradeRequested event, Acknowledgment ack) {
        fanout.upgrade(event);
        ack.acknowledge();
    }
}
