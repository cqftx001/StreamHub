package com.streamhub.transcoder.service;

import com.streamhub.transcoder.entity.Media;
import com.streamhub.transcoder.entity.SourceVideo;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;
import software.amazon.awssdk.core.sync.RequestBody;
import software.amazon.awssdk.core.sync.ResponseTransformer;
import software.amazon.awssdk.services.s3.S3Client;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.DigestOutputStream;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;

@Service
public class MediaProcessor {
    private final S3Client storage;
    private final Ffmpeg ffmpeg;
    private final String bucket;

    public MediaProcessor(S3Client storage, Ffmpeg ffmpeg,
                          @Value("${streamhub.storage.bucket:streamhub}") String bucket) {
        this.storage = storage;
        this.ffmpeg = ffmpeg;
        this.bucket = bucket;
    }

    public Media process(SourceVideo video) throws IOException, InterruptedException {
        Path dir = Files.createTempDirectory("streamhub-");
        try {
            download(video, dir.resolve("input"));
            int duration = ffmpeg.encode(dir);
            String prefix = "processed/" + video.id() + "/";
            String playback = prefix + "playback.mp4";
            String cover = prefix + "cover.jpg";
            storage.putObject(b -> b.bucket(bucket).key(playback).contentType("video/mp4"),
                    RequestBody.fromFile(dir.resolve("playback.mp4")));
            storage.putObject(b -> b.bucket(bucket).key(cover).contentType("image/jpeg"),
                    RequestBody.fromFile(dir.resolve("cover.jpg")));
            return new Media(playback, cover, duration);
        } finally {
            try (var files = Files.list(dir)) {
                for (Path file : files.toList()) {
                    Files.deleteIfExists(file);
                }
            }
            Files.deleteIfExists(dir);
        }
    }

    private void download(SourceVideo video, Path input) throws IOException {
        MessageDigest digest;
        try {
            digest = MessageDigest.getInstance("MD5");
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
        try (var out = new DigestOutputStream(Files.newOutputStream(input), digest)) {
            storage.getObject(b -> b.bucket(bucket).key(video.objectKey()), ResponseTransformer.toOutputStream(out));
        }
        if (Files.size(input) != video.sizeBytes() || !HexFormat.of().formatHex(digest.digest()).equals(video.md5())) {
            throw new InvalidMediaException("Uploaded media size or MD5 mismatch");
        }
    }
}
