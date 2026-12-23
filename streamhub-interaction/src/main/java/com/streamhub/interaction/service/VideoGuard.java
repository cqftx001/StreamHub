package com.streamhub.interaction.service;

import com.streamhub.common.port.VideoQuery;
import com.streamhub.interaction.error.InteractionErrorCode;
import com.streamhub.interaction.error.InteractionException;
import org.springframework.stereotype.Component;

import java.util.List;

/** Interactions only target published videos. */
@Component
public class VideoGuard {
    private final VideoQuery videos;

    public VideoGuard(VideoQuery videos) {
        this.videos = videos;
    }

    public void checkPublished(long video) {
        var summary = videos.findSummaries(List.of(video)).get(video);
        if (summary == null || !summary.published()) {
            throw new InteractionException(InteractionErrorCode.NOT_FOUND);
        }
    }
}
