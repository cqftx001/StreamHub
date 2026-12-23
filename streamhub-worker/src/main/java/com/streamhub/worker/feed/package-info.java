/**
 * Following-feed consumers (flow ①): fan-out on {@code video.published}, PUSH → PULL upgrade on
 * {@code creator.upgrade}, inbox clean-up on {@code video.deleted} / {@code user.follow}.
 */
package com.streamhub.worker.feed;
