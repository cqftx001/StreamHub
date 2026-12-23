package com.streamhub.worker.feed;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

/**
 * Following-feed limits.
 *
 * @param inboxSize      a follower's inbox keeps only the newest entries (1000 in the plan)
 * @param outboxSize     an author's timeline keeps the newest entries; older works come from MySQL
 * @param fanoutBatch    followers read and written per page during fan-out and upgrade
 * @param backfillSize   newest works copied into the inbox when someone follows a PUSH author ("N" in the plan)
 * @param pushModeTtl    how long a cached PUSH may live; PULL is cached forever because it never changes back
 * @param deletedTtl     how long a delete tombstone lives; must outlast a publish event's possible delay
 *                       (Kafka keeps messages for 7 days by default)
 */
@ConfigurationProperties("streamhub.feed")
public record FeedProperties(@DefaultValue("1000") int inboxSize,
                             @DefaultValue("1000") int outboxSize,
                             @DefaultValue("500") int fanoutBatch,
                             @DefaultValue("20") int backfillSize,
                             @DefaultValue("10m") Duration pushModeTtl,
                             @DefaultValue("7d") Duration deletedTtl) {

    public FeedProperties {
        // fanoutBatch is a page size of FollowQuery.followers, which accepts 1..1000.
        if (inboxSize < 1 || outboxSize < 1 || fanoutBatch < 1 || fanoutBatch > 1000 || backfillSize < 0
                || pushModeTtl == null || pushModeTtl.isNegative() || pushModeTtl.isZero()
                || deletedTtl == null || deletedTtl.isNegative() || deletedTtl.isZero()) {
            throw new IllegalArgumentException("invalid streamhub.feed settings");
        }
    }
}
