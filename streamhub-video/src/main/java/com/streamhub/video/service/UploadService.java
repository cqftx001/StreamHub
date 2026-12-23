package com.streamhub.video.service;

import com.baomidou.mybatisplus.core.toolkit.IdWorker;
import com.streamhub.common.event.EventIds;
import com.streamhub.video.dto.CompleteUpload;
import com.streamhub.video.dto.InitUpload;
import com.streamhub.video.entity.Video;
import com.streamhub.video.error.VideoErrorCode;
import com.streamhub.video.error.VideoException;
import com.streamhub.video.mapper.VideoMapper;
import com.streamhub.video.vo.UploadPlan;
import com.streamhub.video.vo.VideoStatus;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;

@Service
public class UploadService {
    private final VideoMapper videos;
    private final MultipartStorage storage;
    private final TransactionTemplate transactions;
    private final ApplicationEventPublisher events;

    public UploadService(VideoMapper videos, MultipartStorage storage, TransactionTemplate transactions,
                         ApplicationEventPublisher events) {
        this.videos = videos;
        this.storage = storage;
        this.transactions = transactions;
        this.events = events;
    }

    public UploadPlan init(long author, InitUpload request) {
        long id = IdWorker.getId();
        String md5 = request.md5().toLowerCase(Locale.ROOT);
        String reusable = videos.reusable(md5, request.size());
        String key = reusable == null ? "original/" + author + "/" + id : reusable;
        UploadPlan plan = reusable == null ? storage.start(id, key, request.size())
                : new UploadPlan(Long.toString(id), true, null, 0, List.of());
        Video video = new Video(id, author, request.title().strip(), md5, request.size(), key, plan.uploadId(),
                plan.instant() ? "TRANSCODING" : "UPLOADING", EventIds.next(),
                Instant.now().truncatedTo(ChronoUnit.MILLIS));
        try {
            transactions.executeWithoutResult(tx -> {
                videos.insert(video);
                events.publishEvent(video);
                if (plan.instant()) {
                    events.publishEvent(video.uploaded());
                }
            });
        } catch (RuntimeException failure) {
            if (!plan.instant()) {
                storage.abort(key, plan.uploadId());
            }
            throw failure;
        }
        return plan;
    }

    public VideoStatus complete(long author, CompleteUpload request) {
        Video video = owned(author, request.videoId());
        if (!request.uploadId().equals(video.uploadId())) {
            throw new VideoException(VideoErrorCode.INVALID_UPLOAD);
        }
        if ("UPLOADING".equals(video.status())) {
            storage.finish(video, request);
            transactions.executeWithoutResult(tx -> {
                if (videos.begin(video.id()) == 1) {
                    events.publishEvent(video.uploaded());
                }
            });
        }
        return status(author, video.id());
    }

    public VideoStatus status(long author, long id) {
        return new VideoStatus(Long.toString(id), owned(author, id).status());
    }

    private Video owned(long author, long id) {
        Video video = videos.owned(id, author);
        if (video == null) {
            throw new VideoException(VideoErrorCode.NOT_FOUND);
        }
        return video;
    }
}
