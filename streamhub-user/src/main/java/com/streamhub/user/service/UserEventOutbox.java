package com.streamhub.user.service;

import com.streamhub.common.event.DomainEvent;
import com.streamhub.user.mapper.OutboxMapper;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Service
public class UserEventOutbox {
    private final OutboxMapper mapper;
    private final JsonMapper json;
    private final ApplicationEventPublisher events;

    public UserEventOutbox(OutboxMapper mapper, JsonMapper json, ApplicationEventPublisher events) {
        this.mapper = mapper;
        this.json = json;
        this.events = events;
    }

    @Transactional(propagation = Propagation.MANDATORY)
    public void enqueue(String topic, DomainEvent event) {
        mapper.enqueue(topic, event.partitionKey(), event.getClass().getSimpleName(), json.writeValueAsString(event));
        events.publishEvent(new Queued());
    }

    record Queued() {
    }
}
