package com.streamhub.user.service;

import com.streamhub.common.event.CreatorUpgradeRequested;
import com.streamhub.common.event.KafkaTopics;
import com.streamhub.common.event.UserFollowed;
import com.streamhub.common.event.UserUnfollowed;
import com.streamhub.common.port.CreatorUpgradeCommand;
import com.streamhub.user.error.UserErrorCode;
import com.streamhub.user.error.UserException;
import com.streamhub.user.mapper.FollowMapper;
import com.streamhub.user.mapper.RelationMapper;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;

@Service
public class FollowService implements CreatorUpgradeCommand {
    private final RelationMapper relations;
    private final FollowMapper queries;
    private final UserEventOutbox outbox;
    private final long threshold;

    public FollowService(RelationMapper relations, FollowMapper queries, UserEventOutbox outbox,
                         @Value("${streamhub.feed.fanout-threshold:10000}") long threshold) {
        if (threshold < 1) {
            throw new IllegalArgumentException("streamhub.feed.fanout-threshold must be positive");
        }
        this.relations = relations;
        this.queries = queries;
        this.outbox = outbox;
        this.threshold = threshold;
    }

    @Transactional
    public void follow(long follower, long author) {
        if (follower == author) {
            throw new UserException(UserErrorCode.SELF_FOLLOW);
        }
        lockPair(follower, author);
        if (queries.isFollowing(follower, author)) {
            return;
        }
        relations.follow(follower, author);
        relations.changeFollowing(follower, 1);
        relations.changeFollowers(author, 1);
        Instant now = Instant.now();
        outbox.enqueue(KafkaTopics.USER_FOLLOW, UserFollowed.of(follower, author, now));
        if (relations.requestUpgrade(author, threshold) == 1) {
            outbox.enqueue(KafkaTopics.CREATOR_UPGRADE,
                    CreatorUpgradeRequested.of(author, relations.countFollowers(author), now));
        }
    }

    @Transactional
    public void unfollow(long follower, long author) {
        if (follower == author) {
            return;
        }
        lockPair(follower, author);
        if (relations.unfollow(follower, author) == 1) {
            relations.changeFollowing(follower, -1);
            relations.changeFollowers(author, -1);
            outbox.enqueue(KafkaTopics.USER_FOLLOW, UserUnfollowed.of(follower, author, Instant.now()));
        }
    }

    // Both directions of a mutual follow acquire the same locks in the same order.
    private void lockPair(long follower, long author) {
        if (relations.lockStat(Math.min(follower, author)) == null
                || relations.lockStat(Math.max(follower, author)) == null) {
            throw new UserException(UserErrorCode.NOT_FOUND);
        }
    }

    /** The feed worker calls this only after populating every follower's pull list. */
    @Override
    @Transactional
    public boolean completeUpgrade(long author) {
        return relations.completeUpgrade(author) == 1;
    }
}
