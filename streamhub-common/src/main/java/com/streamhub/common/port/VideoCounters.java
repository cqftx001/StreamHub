package com.streamhub.common.port;

/** Interaction counters of one video. */
public record VideoCounters(long videoId, long likeCount, long commentCount, long favoriteCount, long playCount) {

    public static VideoCounters zero(long videoId) {
        return new VideoCounters(videoId, 0, 0, 0, 0);
    }
}
