package com.streamhub.transcoder;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Isolated FFmpeg transcoding service: separate consumer group, bounded concurrency, CPU and memory quotas.
 */
@SpringBootApplication(scanBasePackages = "com.streamhub")
public class StreamHubTranscoderApplication {

    public static void main(String[] args) {
        SpringApplication.run(StreamHubTranscoderApplication.class, args);
    }
}
