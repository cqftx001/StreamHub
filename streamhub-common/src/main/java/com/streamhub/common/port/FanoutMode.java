package com.streamhub.common.port;

/** How an author's new videos reach followers (flow ①). Only PUSH → PULL is allowed, never back (C1). */
public enum FanoutMode {
    /** Written into each follower's inbox at publish time. */
    PUSH,
    /** Followers read the author's outbox when they load the feed. */
    PULL
}
