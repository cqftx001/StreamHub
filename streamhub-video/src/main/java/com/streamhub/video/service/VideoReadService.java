package com.streamhub.video.service;

import com.streamhub.common.port.VideoCounterQuery;
import com.streamhub.common.port.VideoCounters;
import com.streamhub.common.port.VideoQuery;
import com.streamhub.common.port.VideoSummary;
import com.streamhub.video.cache.VideoCache;
import com.streamhub.video.entity.VideoMetadata;
import com.streamhub.video.error.VideoErrorCode;
import com.streamhub.video.error.VideoException;
import com.streamhub.video.vo.VideoDetail;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

@Service
public class VideoReadService implements VideoQuery {
    private final VideoCache cache;
    private final VideoUrls urls;
    private final ObjectProvider<VideoCounterQuery> counters;

    public VideoReadService(VideoCache cache, VideoUrls urls, ObjectProvider<VideoCounterQuery> counters) {
        this.cache = cache;
        this.urls = urls;
        this.counters = counters;
    }

    public VideoDetail detail(long id) {
        var video = cache.find(List.of(id)).get(id);
        if (video == null) {
            throw new VideoException(VideoErrorCode.NOT_FOUND);
        }
        // Counts come from the counter port. Do not store volatile counts in the metadata cache.
        var query = counters.getIfAvailable();
        var counts = query == null ? VideoCounters.zero(id) : query.findCounters(List.of(id)).get(id);
        return new VideoDetail(Long.toString(id), Long.toString(video.authorId()), video.title(),
                urls.sign(video.playbackKey()), urls.sign(video.coverKey()), video.durationSeconds(),
                video.publishedAt(), counts.likeCount(), counts.commentCount(), counts.favoriteCount(), counts.playCount());
    }

    @Override
    public Map<Long, VideoSummary> findSummaries(Collection<Long> ids) {
        Map<Long, VideoSummary> result = new HashMap<>();
        for (VideoMetadata video : cache.find(ids).values()) {
            result.put(video.id(), new VideoSummary(video.id(), video.authorId(), video.title(),
                    urls.sign(video.coverKey()), video.durationSeconds(), true, video.publishedAt()));
        }
        return result;
    }
}
