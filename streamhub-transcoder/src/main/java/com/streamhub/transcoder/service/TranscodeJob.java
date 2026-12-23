package com.streamhub.transcoder.service;

import com.streamhub.common.event.VideoUploaded;
import com.streamhub.transcoder.mapper.TranscodeMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import software.amazon.awssdk.core.exception.SdkException;

import java.io.IOException;
import java.util.UUID;

@Service
public class TranscodeJob {
    private static final Logger log = LoggerFactory.getLogger(TranscodeJob.class);
    private final TranscodeMapper mapper;
    private final PublicationService publications;
    private final MediaProcessor processor;

    public TranscodeJob(TranscodeMapper mapper, PublicationService publications, MediaProcessor processor) {
        this.mapper = mapper;
        this.publications = publications;
        this.processor = processor;
    }

    public void run(VideoUploaded event) throws InvalidMediaException {
        try {
            process(event);
        } catch (InvalidMediaException invalid) {
            log.warn("Invalid media video={} event={}: {}", event.videoId(), event.eventId(), invalid.getMessage());
            throw invalid;
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            log.warn("Transcode interrupted, scan will recover video={}", event.videoId());
        } catch (SdkException | DataAccessException | TransactionException | IOException temporary) {
            // TRANSCODING and its scheduled retry were committed before the original event was sent.
            // A failed lease release is also recoverable once the lease expires.
            log.warn("Deferred video={} event={} to upload scan after {}", event.videoId(), event.eventId(),
                    temporary.getClass().getSimpleName());
        }
    }

    private void process(VideoUploaded event) throws IOException, InterruptedException {
        String token = UUID.randomUUID().toString();
        if (mapper.claim(event, token) == 0) {
            return;
        }
        try {
            var source = mapper.source(event.videoId());
            var existing = mapper.reusable(source);
            var media = existing != null ? existing : processor.process(source);
            publications.publish(source, media, token);
        } finally {
            mapper.release(event.videoId(), token);
        }
    }
}
