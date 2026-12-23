package com.streamhub.user.service;

import com.streamhub.common.messaging.EventPublisher;
import com.streamhub.user.entity.OutboxEvent;
import com.streamhub.user.mapper.OutboxMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import tools.jackson.databind.json.JsonMapper;

import java.util.concurrent.Executor;

@Component
public class UserEventDispatcher {
    private static final Logger log = LoggerFactory.getLogger(UserEventDispatcher.class);
    private final OutboxMapper mapper;
    private final EventPublisher publisher;
    private final JsonMapper json;
    private final Executor executor;
    private final Executor completions;

    public UserEventDispatcher(OutboxMapper mapper, EventPublisher publisher, JsonMapper json,
                               @Qualifier("userEventExecutor") Executor executor,
                               @Qualifier("userEventCompletionExecutor") Executor completions) {
        this.mapper = mapper;
        this.publisher = publisher;
        this.json = json;
        this.executor = executor;
        this.completions = completions;
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void afterCommit(UserEventOutbox.Queued event) {
        wakeUp();
    }

    @Scheduled(fixedDelay = 5000)
    public void wakeUp() {
        executor.execute(this::dispatch);
    }

    private void dispatch() {
        for (OutboxEvent row : mapper.due()) {
            if (mapper.claim(row.id()) != 1) {
                continue;
            }
            try {
                publisher.publish(row.topic(), row.decode(json))
                        .handleAsync((ignored, failure) -> {
                            complete(row.id(), failure);
                            return null;
                        }, completions);
            } catch (RuntimeException failure) {
                complete(row.id(), failure);
            }
        }
    }

    private void complete(long id, Throwable sendFailure) {
        try {
            if (sendFailure != null) {
                mapper.retry(id);
                log.warn("Will retry user event id={}", id, sendFailure);
                return;
            }
            mapper.acknowledge(id);
        } catch (RuntimeException databaseFailure) {
            log.error("Outbox {} failed, lease will expire: id={}",
                    sendFailure == null ? "acknowledgement" : "retry update", id, databaseFailure);
            return;
        }
        wakeUp();
    }
}
