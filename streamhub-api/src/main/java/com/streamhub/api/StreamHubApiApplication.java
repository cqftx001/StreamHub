package com.streamhub.api;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

/**
 * Public HTTP API: composition root of the business modules.
 */
@SpringBootApplication(scanBasePackages = "com.streamhub")
public class StreamHubApiApplication {

    public static void main(String[] args) {
        SpringApplication.run(StreamHubApiApplication.class, args);
    }
}
