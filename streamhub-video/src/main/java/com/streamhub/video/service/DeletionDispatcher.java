package com.streamhub.video.service;

import com.streamhub.common.event.KafkaTopics;
import com.streamhub.common.event.VideoDeleted;
import com.streamhub.common.messaging.EventPublisher;
import com.streamhub.video.mapper.VideoEditMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;

@Component
public class DeletionDispatcher {
    private static final Logger log = LoggerFactory.getLogger(DeletionDispatcher.class);
    private final EventPublisher publisher;
    private final VideoEditMapper mapper;
    private final TransactionTemplate confirmation;

    public DeletionDispatcher(EventPublisher publisher, VideoEditMapper mapper, PlatformTransactionManager manager) {
        this.publisher = publisher;
        this.mapper = mapper;
        this.confirmation = new TransactionTemplate(manager);
        confirmation.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void send(VideoDeleted event) {
        try {
            publisher.publish(KafkaTopics.VIDEO_DELETED, event)
                    .thenRunAsync(() -> confirmation.executeWithoutResult(tx -> mapper.confirmed(event)))
                    .exceptionally(failure -> {
                        log.warn("Deletion unconfirmed for video {}, scan will retry", event.videoId(), failure);
                        return null;
                    });
        } catch (RuntimeException failure) {
            log.warn("Deletion scan will retry video {}", event.videoId(), failure);
        }
    }

    @Scheduled(fixedDelay = 30000, initialDelay = 30000)
    public void recover() {
        for (var event : mapper.pending()) {
            if (mapper.defer(event) == 1) {
                send(event);
            }
        }
    }
}
