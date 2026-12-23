package com.streamhub.video.service;

import com.streamhub.video.error.VideoErrorCode;
import com.streamhub.video.error.VideoException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import software.amazon.awssdk.core.exception.SdkException;
import software.amazon.awssdk.services.s3.presigner.S3Presigner;

import java.time.Duration;

@Component
public class VideoUrls {
    private final S3Presigner signer;
    private final String bucket;

    public VideoUrls(S3Presigner signer, @Value("${streamhub.storage.bucket:streamhub}") String bucket) {
        this.signer = signer;
        this.bucket = bucket;
    }

    public String sign(String key) {
        try {
            return signer.presignGetObject(p -> p.signatureDuration(Duration.ofMinutes(30))
                    .getObjectRequest(b -> b.bucket(bucket).key(key))).url().toString();
        } catch (SdkException unavailable) {
            throw new VideoException(VideoErrorCode.STORAGE);
        }
    }
}
