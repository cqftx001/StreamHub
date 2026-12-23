package com.streamhub.transcoder.service;

import com.streamhub.common.event.KafkaTopics;
import com.streamhub.common.event.VideoUploaded;
import com.streamhub.common.messaging.EventPublisher;
import com.streamhub.transcoder.mapper.TranscodeMapper;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.apache.kafka.common.TopicPartition;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.kafka.annotation.KafkaListener;
import org.springframework.kafka.config.KafkaListenerEndpointRegistry;
import org.springframework.kafka.listener.MessageListenerContainer;
import org.springframework.kafka.support.Acknowledgment;
import org.springframework.stereotype.Component;

import java.util.Objects;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.Semaphore;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

@Component
public class TranscodeListener {
    public static final String LISTENER_ID = "transcode-uploads";
    private static final Logger log = LoggerFactory.getLogger(TranscodeListener.class);
    private final TranscodeMapper mapper;
    private final TranscodeJob job;
    private final Semaphore slots;
    private final Executor workers;
    private final KafkaListenerEndpointRegistry registry;
    private final EventPublisher publisher;

    public TranscodeListener(TranscodeMapper mapper, TranscodeJob job, Semaphore slots,
                             @Qualifier("transcodeExecutor") Executor workers,
                             KafkaListenerEndpointRegistry registry, EventPublisher publisher) {
        this.mapper = mapper;
        this.job = job;
        this.slots = slots;
        this.workers = workers;
        this.registry = registry;
        this.publisher = publisher;
    }

    @KafkaListener(id = LISTENER_ID, idIsGroup = false, topics = KafkaTopics.VIDEO_UPLOADED,
            containerPostProcessor = "uploadAsyncAcks", concurrency = "${streamhub.kafka.partitions:6}",
            properties = "max.poll.records=1")
    public void uploaded(ConsumerRecord<String, VideoUploaded> record, Acknowledgment ack) {
        var partition = new TopicPartition(record.topic(), record.partition());
        var parent = Objects.requireNonNull(registry.getListenerContainer(LISTENER_ID));
        var container = parent.getContainerFor(record.topic(), record.partition());
        container.pausePartition(partition);
        try {
            workers.execute(() -> process(record.value(), container, partition, ack));
        } catch (RejectedExecutionException saturated) {
            // During shutdown/rebalance the durable TRANSCODING row is still eligible for scanning.
            log.warn("Deferring video={} to upload scan because executor is full", record.value().videoId());
            finish(container, partition, ack);
        }
    }

    private void process(VideoUploaded event, MessageListenerContainer container,
                         TopicPartition partition, Acknowledgment ack) {
        try {
            slots.acquire();
            try {
                job.run(event);
            } finally {
                slots.release();
            }
        } catch (InvalidMediaException permanent) {
            sendToDlq(event);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            log.warn("Worker interrupted, upload scan will retry video={}", event.videoId());
        } catch (RuntimeException failure) {
            log.error("Unexpected transcode failure, upload scan will retry video={}", event.videoId(), failure);
        } finally {
            finish(container, partition, ack);
        }
    }

    private void sendToDlq(VideoUploaded event) {
        try {
            publisher.publish(KafkaTopics.dlq(KafkaTopics.VIDEO_UPLOADED), event).get(15, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            log.warn("DLQ delivery interrupted, scan will recover video={}", event.videoId());
        } catch (ExecutionException | TimeoutException | RuntimeException failure) {
            log.error("DLQ delivery unconfirmed, scan will recover video={}", event.videoId(), failure);
        }
    }

    private void finish(MessageListenerContainer container, TopicPartition partition, Acknowledgment ack) {
        // Spring queues off-thread acknowledgments and partition operations for the consumer thread.
        // Workers never touch KafkaConsumer directly. asyncAcks keeps poll() running until completion.
        try {
            ack.acknowledge();
        } finally {
            container.resumePartition(partition);
        }
    }

    @KafkaListener(topics = KafkaTopics.VIDEO_UPLOADED + KafkaTopics.DLQ_SUFFIX,
            groupId = "streamhub-transcoder-failures")
    public void exhausted(VideoUploaded event, Acknowledgment ack) {
        mapper.fail(event);
        ack.acknowledge();
    }
}
