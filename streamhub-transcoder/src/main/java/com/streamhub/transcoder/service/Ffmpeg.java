package com.streamhub.transcoder.service;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.concurrent.TimeUnit;

@Component
public class Ffmpeg {
    private final String executable;
    private final String probe;
    private final Duration timeout;

    public Ffmpeg(@Value("${streamhub.transcoder.executable:ffmpeg}") String executable,
                  @Value("${streamhub.transcoder.probe:ffprobe}") String probe,
                  @Value("${streamhub.transcoder.ffmpeg-timeout:10m}") Duration timeout) {
        if (timeout.isNegative() || timeout.isZero() || timeout.compareTo(Duration.ofMinutes(30)) > 0) {
            throw new IllegalArgumentException("FFmpeg timeout must be positive and at most 30 minutes");
        }
        this.executable = executable;
        this.probe = probe;
        this.timeout = timeout;
    }

    public int encode(Path directory) throws IOException, InterruptedException {
        // Only local media containers. Disable playlist/network protocols and never invoke a shell.
        ProcessBuilder encoder = new ProcessBuilder(executable, "-nostdin", "-hide_banner", "-loglevel", "error",
                "-protocol_whitelist", "file", "-format_whitelist", "mov,mp4,m4a,3gp,3g2,mj2,matroska,webm,avi,flv,mpegts",
                "-i", "input", "-map", "0:v:0", "-map", "0:a:0?",
                "-vf", "scale=trunc(iw/2)*2:trunc(ih/2)*2", "-c:v", "libx264", "-preset", "veryfast",
                "-pix_fmt", "yuv420p", "-c:a", "aac", "-movflags", "+faststart", "playback.mp4",
                "-map", "0:v:0", "-frames:v", "1", "-q:v", "3", "cover.jpg")
                .directory(directory.toFile()).redirectOutput(ProcessBuilder.Redirect.DISCARD);
        run(encoder, "FFmpeg", timeout);
        if (!usable(directory.resolve("cover.jpg")) || !usable(directory.resolve("playback.mp4"))) {
            throw new InvalidMediaException("FFmpeg produced no usable media");
        }
        // FFmpeg progress can refer to the one-frame cover. Probe the completed MP4 itself.
        Path duration = directory.resolve("duration");
        ProcessBuilder reader = new ProcessBuilder(probe, "-v", "error", "-show_entries", "format=duration",
                "-of", "default=noprint_wrappers=1:nokey=1", "playback.mp4")
                .directory(directory.toFile()).redirectOutput(duration.toFile());
        run(reader, "ffprobe", Duration.ofSeconds(10));
        double seconds;
        try {
            seconds = Double.parseDouble(Files.readString(duration).strip());
        } catch (NumberFormatException malformed) {
            throw new InvalidMediaException("Unreadable output duration");
        }
        if (!Double.isFinite(seconds) || seconds <= 0 || seconds > Integer.MAX_VALUE) {
            throw new InvalidMediaException("Invalid output duration");
        }
        return Math.max(1, Math.toIntExact(Math.round(seconds)));
    }

    private static boolean usable(Path file) throws IOException {
        return Files.isRegularFile(file) && Files.size(file) > 0;
    }

    private static void run(ProcessBuilder builder, String tool, Duration limit)
            throws IOException, InterruptedException {
        Process child = builder.start();
        var tail = new ErrorTail();
        Thread drain = Thread.startVirtualThread(() -> tail.read(child.getErrorStream()));
        boolean exited;
        try {
            exited = child.waitFor(limit.toMillis(), TimeUnit.MILLISECONDS);
        } finally {
            if (child.isAlive()) {
                child.destroyForcibly().waitFor();
            }
            drain.join();
        }
        if (!exited || child.exitValue() != 0) {
            String reason = exited ? " exited with code " + child.exitValue() : " timed out";
            throw new InvalidMediaException(tool + reason + ": " + tail.summary());
        }
    }

    // Drain concurrently to prevent pipe backpressure. Never retain unbounded attacker-controlled output.
    private static final class ErrorTail {
        private final byte[] ring = new byte[2048];
        private int next;
        private boolean wrapped;

        void read(InputStream input) {
            try (input) {
                int count;
                while ((count = input.read(ring, next, ring.length - next)) != -1) {
                    next += count;
                    if (next == ring.length) {
                        wrapped = true;
                        next = 0;
                    }
                }
            } catch (IOException closed) {
                // A forcible timeout can close the pipe before EOF. Keep what was already drained.
            }
        }

        String summary() {
            String prefix = wrapped ? new String(ring, next, ring.length - next, StandardCharsets.UTF_8) : "";
            return (prefix + new String(ring, 0, next, StandardCharsets.UTF_8))
                    .replaceAll("(?i)https?://\\S+", "[url]")
                    .replaceAll("[\\p{Cntrl}\\p{Zl}\\p{Zp}]+", " ").strip();
        }
    }
}
