package com.streamhub.transcoder;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

/** On Linux CI use the exact static binaries copied into the production image. */
final class MediaTools {
    static String ffmpeg = "ffmpeg";
    static String ffprobe = "ffprobe";

    static void prepare() throws Exception {
        if (!System.getProperty("os.name").equals("Linux")) {
            return;
        }
        Path tools = Files.createTempDirectory("ffmpeg-test-");
        tools.toFile().deleteOnExit();
        String id = run("docker", "create", "mwader/static-ffmpeg:7.1.1", "-version").strip();
        try {
            ffmpeg = extract(id, tools, "ffmpeg");
            ffprobe = extract(id, tools, "ffprobe");
        } finally {
            run("docker", "rm", id);
        }
    }

    private static String extract(String id, Path directory, String binary) throws Exception {
        Path path = directory.resolve(binary);
        run("docker", "cp", id + ":/" + binary, path.toString());
        path.toFile().deleteOnExit();
        return path.toString();
    }

    static String run(String... args) throws IOException, InterruptedException {
        var process = new ProcessBuilder(args).redirectError(ProcessBuilder.Redirect.INHERIT).start();
        try {
            if (!process.waitFor(180, TimeUnit.SECONDS) || process.exitValue() != 0) {
                throw new IOException("Test fixture command failed: " + args[0]);
            }
            return new String(process.getInputStream().readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        } finally {
            if (process.isAlive()) {
                process.destroyForcibly().waitFor();
            }
        }
    }
}
