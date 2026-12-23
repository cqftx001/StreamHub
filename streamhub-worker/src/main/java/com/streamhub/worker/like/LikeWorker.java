package com.streamhub.worker.like;

import com.streamhub.common.event.KafkaTopics;
import com.streamhub.common.event.LikeChanged;
import com.streamhub.common.messaging.EventPublisher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.util.List;

@Component
@EnableScheduling
public class LikeWorker {
    private static final String ID = "like-write-behind";
    private static final Logger log = LoggerFactory.getLogger(LikeWorker.class);
    private final LikeWriteService writes;
    private final LikeWriteMapper mapper;
    private final EventPublisher publisher;
    private final KafkaListenerEndpointRegistry listeners;
    private final ApplicationEventPublisher localEvents;

    public record CountsCommitted(List<Long> videoIds) {}

    public LikeWorker(LikeWriteService writes, LikeWriteMapper mapper, EventPublisher publisher,
                      KafkaListenerEndpointRegistry listeners, ApplicationEventPublisher localEvents) {
        this.writes = writes;
        this.mapper = mapper;
        this.publisher = publisher;
        this.listeners = listeners;
        this.localEvents = localEvents;
    }

    // Only the API runs Flyway. A worker starting first must not dead-letter valid events.
    @Scheduled(fixedDelay = 10000)
    public void startWhenReady() {
        var listener = listeners.getListenerContainer(ID);
        if (listener != null && !listener.isRunning() && mapper.ready()) {
            listener.start();
        }
    }

    @KafkaListener(id = ID, groupId = "streamhub-like-write-behind", batch = "true",
            autoStartup = "false", topics = KafkaTopics.INTERACTION_LIKE)
    public void consume(List<LikeChanged> events, Acknowledgment ack) {
        writes.persist(events);
        // persist has committed. Notify synchronous listeners even on a duplicate delivery so a failed
        // ranking write can be repaired before acknowledging this batch.
        var ids = events.stream().map(LikeChanged::videoId).distinct().toList();
        if (!ids.isEmpty()) {
            localEvents.publishEvent(new CountsCommitted(ids));
        }
        ack.acknowledge();
    }

    @Scheduled(fixedDelay = 60000, initialDelay = 60000)
    public void retry() {
        if (!mapper.ready()) {
            return;
        }
        for (var event : mapper.pending()) {
            if (mapper.claim(event.eventId()) != 1) {
                continue;
            }
            try {
                publisher.publish(KafkaTopics.INTERACTION_LIKE, event)
                        .thenRunAsync(() -> mapper.confirm(event.eventId()))
                        .exceptionally(failure -> {
                            log.warn("Like retry unconfirmed for event {}", event.eventId(), failure);
                            return null;
                        });
            } catch (RuntimeException failure) {
                log.warn("Like retry deferred for event {}", event.eventId(), failure);
            }
        }
    }
}
