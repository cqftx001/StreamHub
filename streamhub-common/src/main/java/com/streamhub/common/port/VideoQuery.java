package com.streamhub.common.port;

import java.util.Collection;
import java.util.Map;

/** Video metadata. Implemented by the video module. */
public interface VideoQuery {

    /**
     * Summaries keyed by video id. Ids that do not exist or are deleted are absent from the map; callers
     * drop them from feeds.
     */
    Map<Long, VideoSummary> findSummaries(Collection<Long> videoIds);
}
