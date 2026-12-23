package com.streamhub.worker.feed;

import com.streamhub.common.event.CreatorUpgradeRequested;
import com.streamhub.common.event.UserFollowed;
import com.streamhub.common.event.UserUnfollowed;
import com.streamhub.common.event.VideoDeleted;
import com.streamhub.common.event.VideoPublished;
import com.streamhub.common.port.CreatorUpgradeCommand;
import com.streamhub.common.port.FanoutMode;
import com.streamhub.common.port.FollowQuery;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.function.Consumer;

/**
 * Write side of the following feed (flow ①). Every operation is idempotent (ZADD,
 * SADD, SREM and ZREM of the same member are no-ops the second time), so a redelivered event is harmless.
 */
@Service
public class FeedFanoutService {
    private static final Logger log = LoggerFactory.getLogger(FeedFanoutService.class);
    private final FeedTimelines timelines;
    private final FanoutModes modes;
    private final FollowQuery follows;
    private final CreatorUpgradeCommand upgrades;
    private final FeedProperties properties;

    FeedFanoutService(FeedTimelines timelines, FanoutModes modes, FollowQuery follows,
                      CreatorUpgradeCommand upgrades, FeedProperties properties) {
        this.timelines = timelines;
        this.modes = modes;
        this.follows = follows;
        this.upgrades = upgrades;
        this.properties = properties;
    }

    /**
     * Always writes the author's own timeline first, then pushes into every follower's inbox if the author
     * is PUSH. The timeline goes first so that a follow that lands during the fan-out is covered by either
     * the follower page or the follow back-fill (which copies from the timeline).
     *
     * <p>Publish and delete arrive on different topics, so a delete can be consumed first. {@link #deleted}
     * sets a tombstone before it removes the video; this method checks the tombstone before writing and
     * again after the timeline write. A delete whose tombstone is set after the second check removes the
     * video itself, because its ZREM runs after our ZADD. Either way the timeline ends without it.
     *
     * <p>A delete can also complete entirely between the first check and the ZADD, so
     * <ul>
     *   <li>a tombstone hit on the first check still removes the video (idempotent), so a redelivery after a
     *       ZADD whose reply was lost cleans up instead of acknowledging a deleted member;</li>
     *   <li>the outbox is trimmed only after the second check passed, so an unconfirmed write never pushes
     *       the oldest work out;</li>
     *   <li>a back-fill that runs inside the window skips tombstoned members and tops up to N
     *       ({@link FeedTimelines#recentOutbox}).</li>
     * </ul>
     * A delete landing between the second check and the trim can still cost the outbox its oldest entry;
     * the outbox is a cache of the newest works (the profile page falls back to MySQL), so this is accepted
     * under eventual consistency (C3).
     */
    public void published(VideoPublished event) {
        if (timelines.isDeleted(event.videoId())) {
            timelines.removeFromOutbox(event.authorId(), event.videoId());
            return;
        }
        long score = event.occurredAt().toEpochMilli();
        timelines.addToOutbox(event.authorId(), event.videoId(), score);
        if (timelines.isDeleted(event.videoId())) {
            timelines.removeFromOutbox(event.authorId(), event.videoId());
            return;
        }
        timelines.trimOutbox(event.authorId());
        if (modes.get(event.authorId()) == FanoutMode.PULL) {
            return;
        }
        forEachFollowerPage(event.authorId(), page -> timelines.pushToInboxes(page, event.videoId(), score));
    }

    /**
     * Tombstone first, then remove (see {@link #published}). Inboxes are not cleaned: the read side drops
     * videos that the video module no longer returns.
     */
    public void deleted(VideoDeleted event) {
        timelines.markDeleted(event.videoId());
        timelines.removeFromOutbox(event.authorId(), event.videoId());
    }

    public void followed(UserFollowed event) {
        if (modes.get(event.followeeId()) == FanoutMode.PULL) {
            timelines.addPullFollow(List.of(event.followerId()), event.followeeId());
        } else {
            timelines.addToInbox(event.followerId(),
                    timelines.recentOutbox(event.followeeId(), properties.backfillSize()));
        }
    }

    /** The inbox keeps the author's old entries; the read side filters authors that are no longer followed. */
    public void unfollowed(UserUnfollowed event) {
        timelines.removePullFollow(event.followerId(), event.followeeId());
    }

    /**
     * PUSH → PULL, in the order that can duplicate but never drop (flows.md ① "升级"):
     * <ol>
     *   <li>put the author into every follower's pull list (followers start pulling while the author still pushes);</li>
     *   <li>switch the persisted mode to PULL through the user module, then the cache;</li>
     *   <li>scan the followers once more. Someone who followed during step 1 may have been behind the scan
     *       and seen PUSH (so got a back-fill, not a pull-list entry). Any follow consumed before the PULL
     *       cache write was committed before this second scan starts, so the scan includes it; any follow
     *       consumed after it sees PULL and adds itself.</li>
     * </ol>
     * A redelivery after a completed upgrade repeats only the idempotent scans.
     */
    public void upgrade(CreatorUpgradeRequested event) {
        long author = event.authorId();
        if (follows.fanoutMode(author) == FanoutMode.PUSH) {
            forEachFollowerPage(author, page -> timelines.addPullFollow(page, author));
            if (!upgrades.completeUpgrade(author) && follows.fanoutMode(author) != FanoutMode.PULL) {
                // No pending request (a stray or replayed event). Undo step 1 so that followers do not keep
                // pulling this author's older works that are outside their back-fill window. Upgrade events
                // are keyed by author, so a real request is processed after this one and redoes step 1.
                log.warn("Author {} has no pending upgrade request; staying in PUSH mode", author);
                forEachFollowerPage(author, page -> timelines.removePullFollow(page, author));
                return;
            }
        }
        modes.markPull(author);
        forEachFollowerPage(author, page -> timelines.addPullFollow(page, author));
    }

    private void forEachFollowerPage(long authorId, Consumer<List<Long>> action) {
        Long cursor = null;
        do {
            var page = follows.followers(authorId, cursor, properties.fanoutBatch());
            if (!page.items().isEmpty()) {
                action.accept(page.items());
            }
            cursor = page.nextCursor();
        } while (cursor != null);
    }
}
