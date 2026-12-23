package com.streamhub.video.service;

import com.streamhub.video.dto.CompleteUpload;
import com.streamhub.video.entity.Video;
import com.streamhub.video.error.VideoException;
import com.streamhub.video.vo.UploadPlan;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.S3Client;
import software.amazon.awssdk.services.s3.model.CompletedPart;
import software.amazon.awssdk.services.s3.model.S3Exception;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static com.streamhub.video.error.VideoErrorCode.INVALID_PARTS;
import static com.streamhub.video.error.VideoErrorCode.STORAGE;

@Service
public class MultipartStorage {
    private static final Logger log = LoggerFactory.getLogger(MultipartStorage.class);
    private static final long PART_SIZE = 8L * 1024 * 1024;
    private final S3Client s3;
    private final S3Presigner signer;
    private final String bucket;

    public MultipartStorage(S3Client s3, S3Presigner signer,
                            @Value("${streamhub.storage.bucket:streamhub}") String bucket) {
        this.s3 = s3;
        this.signer = signer;
        this.bucket = bucket;
    }

    public UploadPlan start(long id, String key, long size) {
        String uploadId = null;
        try {
            String session = s3.createMultipartUpload(b -> b.bucket(bucket).key(key)).uploadId();
            uploadId = session;
            List<String> urls = new ArrayList<>();
            for (int i = 0; i < Math.ceilDiv(size, PART_SIZE); i++) {
                int number = i + 1;
                long length = Math.min(PART_SIZE, size - i * PART_SIZE);
                var signed = signer.presignUploadPart(p -> p.signatureDuration(Duration.ofMinutes(30))
                        .uploadPartRequest(b -> b.bucket(bucket).key(key).uploadId(session)
                                .partNumber(number).contentLength(length)));
                urls.add(signed.url().toString());
            }
            return new UploadPlan(Long.toString(id), false, session, PART_SIZE, urls);
        } catch (SdkException failure) {
            if (uploadId != null) {
                abort(key, uploadId);
            }
            throw new VideoException(STORAGE);
        }
    }

    public void abort(String key, String uploadId) {
        try {
            s3.abortMultipartUpload(b -> b.bucket(bucket).key(key).uploadId(uploadId));
        } catch (SdkException failure) {
            log.warn("Multipart cleanup failed for {}", key);
        }
    }

    public void finish(Video video, CompleteUpload command) {
        if (command.parts().size() != Math.ceilDiv(video.sizeBytes(), PART_SIZE)) {
            throw new VideoException(INVALID_PARTS);
        }
        List<CompletedPart> parts = new ArrayList<>();
        for (var part : command.parts()) {
            if (part.partNumber() != parts.size() + 1) {
                throw new VideoException(INVALID_PARTS);
            }
            parts.add(CompletedPart.builder().partNumber(part.partNumber()).eTag(part.etag()).build());
        }
        try {
            try {
                s3.completeMultipartUpload(b -> b.bucket(bucket).key(video.objectKey()).uploadId(video.uploadId())
                        .multipartUpload(m -> m.parts(parts)));
            } catch (S3Exception failure) {
                // A retry may arrive after S3 committed but before MySQL did. The key is unique per upload.
                if (failure.statusCode() != 404) {
                    throw failure;
                }
            }
            var head = s3.headObject(b -> b.bucket(bucket).key(video.objectKey()));
            if (head.contentLength() != video.sizeBytes()) {
                throw new VideoException(INVALID_PARTS);
            }
        } catch (S3Exception failure) {
            throw new VideoException(failure.statusCode() == 400 || failure.statusCode() == 404
                    ? INVALID_PARTS : STORAGE);
        } catch (SdkException failure) {
            throw new VideoException(STORAGE);
        }
    }
}
