package com.streamhub.feed.service;

import com.streamhub.feed.error.FeedErrorCode;
import com.streamhub.feed.error.FeedException;

/**
 * Composite cursor {@code <publish epoch millis>:<videoId>} (the same text format as the author profile page).
 * A page continues strictly after this position in (time desc, videoId desc) order, so entries that share a
 * millisecond are neither repeated nor skipped.
 */
record FeedCursor(long millis, long videoId) {
    static final FeedCursor START = new FeedCursor(Long.MAX_VALUE, Long.MAX_VALUE);
    private static final long MAX_MILLIS = 253402300799999L; // 9999-12-31T23:59:59.999Z

    static FeedCursor parse(String text) {
        if (text == null) {
            return START;
        }
        if (!text.matches("[0-9]{1,15}:[1-9][0-9]{0,18}")) {
            throw new FeedException(FeedErrorCode.INVALID_PAGE);
        }
        String[] parts = text.split(":");
        try {
            long millis = Long.parseLong(parts[0]);
            if (millis > MAX_MILLIS) {
                throw new FeedException(FeedErrorCode.INVALID_PAGE);
            }
            return new FeedCursor(millis, Long.parseLong(parts[1]));
        } catch (NumberFormatException overflow) {
            throw new FeedException(FeedErrorCode.INVALID_PAGE);
        }
    }

    /** Upper score bound for ZREVRANGEBYSCORE (inclusive; ties are then cut by {@link #isAfter}). */
    double maxScore() {
        return this == START ? Double.POSITIVE_INFINITY : millis;
    }

    /** Whether an entry comes after this cursor in feed order. */
    boolean isAfter(TimelineEntry entry) {
        return this == START || entry.score() < millis || (entry.score() == millis && entry.videoId() < videoId);
    }

    String format() {
        return millis + ":" + videoId;
    }

    static FeedCursor of(TimelineEntry entry) {
        return new FeedCursor(entry.score(), entry.videoId());
    }
}
