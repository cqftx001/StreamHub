package com.streamhub.common.port;

import com.streamhub.common.api.CursorPage;

import java.util.Collection;
import java.util.Set;

/** Follow relations and fan-out mode. Implemented by the user module. */
public interface FollowQuery {

    /**
     * Followers of an author, for fan-out. Ordered by follower id ascending; pass the returned
     * {@code nextCursor} to continue. {@code cursor = null} starts from the beginning.
     */
    CursorPage<Long> followers(long authorId, Long cursor, int size);

    /** Authors a user follows, ordered by author id ascending. */
    CursorPage<Long> followees(long userId, Long cursor, int size);

    boolean isFollowing(long followerId, long followeeId);

    /** The subset of {@code authorIds} that {@code userId} follows. */
    Set<Long> followingAmong(long userId, Collection<Long> authorIds);

    /** Persisted fan-out mode; authors without a stat row are PUSH. */
    FanoutMode fanoutMode(long authorId);
}
