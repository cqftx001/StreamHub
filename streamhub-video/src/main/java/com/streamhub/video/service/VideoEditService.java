package com.streamhub.video.service;

import com.streamhub.common.event.VideoDeleted;
import com.streamhub.video.error.VideoErrorCode;
import com.streamhub.video.error.VideoException;
import com.streamhub.video.mapper.VideoEditMapper;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;

@Service
public class VideoEditService {
    private final VideoEditMapper mapper;
    private final ApplicationEventPublisher events;

    public VideoEditService(VideoEditMapper mapper, ApplicationEventPublisher events) {
        this.mapper = mapper;
        this.events = events;
    }

    @Transactional
    public void rename(long id, long author, String title) {
        if (mapper.rename(id, author, title.strip()) != 1) {
            throw new VideoException(VideoErrorCode.NOT_FOUND);
        }
        events.publishEvent(new Changed(id));
    }

    @Transactional
    public void delete(long id, long author) {
        var event = VideoDeleted.of(id, author, Instant.now().truncatedTo(ChronoUnit.MILLIS));
        if (mapper.delete(event) != 1) {
            throw new VideoException(VideoErrorCode.NOT_FOUND);
        }
        events.publishEvent(new Changed(id));
        events.publishEvent(event);
    }

    public record Changed(long id) {
    }
}
