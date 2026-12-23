package com.streamhub.video.service;

import com.streamhub.common.event.KafkaTopics;
import com.streamhub.common.event.VideoUploaded;
import com.streamhub.common.messaging.EventPublisher;
import com.streamhub.video.mapper.VideoMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

@Component
public class UploadDispatcher {
    private static final Logger log = LoggerFactory.getLogger(UploadDispatcher.class);
    private final VideoMapper videos;
    private final EventPublisher publisher;

    public UploadDispatcher(VideoMapper videos, EventPublisher publisher) {
        this.videos = videos;
        this.publisher = publisher;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void send(VideoUploaded event) {
        try {
            publisher.publish(KafkaTopics.VIDEO_UPLOADED, event).whenComplete((ignored, failure) -> {
                if (failure != null) {
                    log.warn("Upload scan will retry video {}", event.videoId());
                }
            });
        } catch (RuntimeException failure) {
            log.warn("Upload scan will retry video {}", event.videoId(), failure);
        }
    }

    @Scheduled(fixedDelay = 60000, initialDelay = 60000)
    public void recover() {
        for (var video : videos.stalled()) {
            if (videos.defer(video.id()) == 1) {
                send(video.uploaded());
            }
        }
    }
}
