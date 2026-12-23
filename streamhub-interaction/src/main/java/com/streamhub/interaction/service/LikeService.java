package com.streamhub.interaction.service;

import com.streamhub.common.event.KafkaTopics;
import com.streamhub.common.event.LikeChanged;
import com.streamhub.common.messaging.EventPublisher;
import com.streamhub.common.redis.RedisKeys;
import com.streamhub.interaction.error.InteractionErrorCode;
import com.streamhub.interaction.error.InteractionException;
import com.streamhub.interaction.mapper.LikeMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Service;

import java.util.List;
import java.util.UUID;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Service
public class LikeService {
    private static final Logger log = LoggerFactory.getLogger(LikeService.class);
    private static final RedisScript<Long> ALLOW = RedisScript.of("""
            local time = redis.call('TIME')
            local ms = time[1] * 1000 + math.floor(time[2] / 1000)
            redis.call('ZREMRANGEBYSCORE', KEYS[1], '-inf', ms - 60000)
            if redis.call('ZCARD', KEYS[1]) >= tonumber(ARGV[1]) then return 0 end
            redis.call('ZADD', KEYS[1], ms, ARGV[2])
            redis.call('EXPIRE', KEYS[1], 60)
            return 1
            """, Long.class);

    private final StringRedisTemplate redis;
    private final VideoGuard guard;
    private final LikeSets sets;
    private final LikeMapper mapper;
    private final EventPublisher publisher;
    private final ApplicationEventPublisher events;
    private final int requestsPerMinute;

    public LikeService(StringRedisTemplate redis, VideoGuard guard, LikeSets sets, LikeMapper mapper,
                       EventPublisher publisher, ApplicationEventPublisher events,
                       @Value("${streamhub.likes.requests-per-minute:120}") int limit) {
        this.redis = redis;
        this.guard = guard;
        this.sets = sets;
        this.mapper = mapper;
        this.publisher = publisher;
        this.events = events;
        this.requestsPerMinute = limit;
    }

    public void checkPublished(long video) {
        guard.checkPublished(video);
    }

    public void change(long video, long user, boolean like) {
        long allowed = redis.execute(ALLOW, List.of(RedisKeys.rateLimit("like", user)),
                Integer.toString(requestsPerMinute), UUID.randomUUID().toString());
        if (allowed == 0) {
            throw new InteractionException(InteractionErrorCode.RATE_LIMITED);
        }
        checkPublished(video);
        sets.change(video, user, like).ifPresent(event -> {
            send(event);
            events.publishEvent(event);
        });
    }

    private void send(LikeChanged event) {
        try {
            publisher.publish(KafkaTopics.INTERACTION_LIKE, event).get(10, TimeUnit.SECONDS);
            return;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException | ExecutionException | TimeoutException unconfirmed) {
            log.warn("Like delivery unconfirmed, saving event {} for retry", event.eventId());
        }
        mapper.compensate(event);
    }
}
