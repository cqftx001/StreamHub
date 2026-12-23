package com.streamhub.feed.service;

import java.util.Comparator;

/** One ZSet entry of an inbox or outbox: video id and publish time in epoch milliseconds. */
record TimelineEntry(long videoId, long score) {
    /** Feed order: newest first, then larger video id first. */
    static final Comparator<TimelineEntry> FEED_ORDER = Comparator.comparingLong(TimelineEntry::score)
            .thenComparingLong(TimelineEntry::videoId).reversed();
}
