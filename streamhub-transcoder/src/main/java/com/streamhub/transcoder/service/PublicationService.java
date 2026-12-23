package com.streamhub.transcoder.service;

import com.streamhub.common.event.KafkaTopics;
import com.streamhub.common.event.VideoPublished;
import com.streamhub.common.messaging.EventPublisher;
import com.streamhub.transcoder.entity.Media;
import com.streamhub.transcoder.entity.SourceVideo;
import com.streamhub.transcoder.mapper.TranscodeMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.concurrent.TimeUnit;

@Service
public class PublicationService {
    private static final Logger log = LoggerFactory.getLogger(PublicationService.class);
    private final TranscodeMapper mapper;
    private final ApplicationEventPublisher events;
    private final EventPublisher publisher;
    private final TransactionTemplate confirmation;

    public PublicationService(TranscodeMapper mapper, ApplicationEventPublisher events, EventPublisher publisher,
                              PlatformTransactionManager manager) {
        this.mapper = mapper;
        this.events = events;
        this.publisher = publisher;
        this.confirmation = new TransactionTemplate(manager);
        confirmation.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    @Transactional
    public void publish(SourceVideo video, Media media, String token) {
        mapper.register(video, media);
        var event = VideoPublished.of(video.id(), video.authorId(), Instant.now().truncatedTo(ChronoUnit.MILLIS));
        if (mapper.publish(event, token) != 1) {
            throw new IllegalStateException("Stale lease or conflicting media for video " + video.id());
        }
        events.publishEvent(event);
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void deliver(VideoPublished event) {
        try {
            publisher.publish(KafkaTopics.VIDEO_PUBLISHED, event).get(15, TimeUnit.SECONDS);
            confirmation.executeWithoutResult(tx -> mapper.confirmed(event));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            log.warn("Interrupted publishing video {}, scan will retry", event.videoId());
        } catch (Exception failure) {
            log.warn("Publication unconfirmed for video {}, scan will retry", event.videoId(), failure);
        }
    }

    @Scheduled(fixedDelay = 30000, initialDelay = 30000)
    public void recover() {
        for (VideoPublished event : mapper.pending()) {
            if (mapper.defer(event) == 1) {
                deliver(event);
            }
        }
    }
}
