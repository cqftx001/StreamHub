package com.streamhub.interaction.vo;

import com.streamhub.common.port.VideoCounters;

public record VideoStats(String videoId, long likeCount, long commentCount, long favoriteCount, long playCount) {
    public static VideoStats from(VideoCounters row) {
        return new VideoStats(Long.toString(row.videoId()), row.likeCount(), row.commentCount(),
                row.favoriteCount(), row.playCount());
    }
}
