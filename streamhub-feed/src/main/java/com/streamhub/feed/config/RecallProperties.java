package com.streamhub.feed.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.DefaultValue;

import java.time.Duration;

@ConfigurationProperties("streamhub.recommend")
public record RecallProperties(@DefaultValue("8") int threads,
                               @DefaultValue Pool hot, @DefaultValue Pool following, @DefaultValue Pool fresh) {
    public RecallProperties {
        if (threads < 1 || threads > 128) {
            throw new IllegalArgumentException("recommend.threads must be between 1 and 128");
        }
    }

    public record Pool(@DefaultValue("50ms") Duration timeout,
                       @DefaultValue("0ms") Duration delay, @DefaultValue("false") boolean fail) {
        public Pool {
            if (!timeout.isPositive() || delay.isNegative()) {
                throw new IllegalArgumentException("Pool timeout must be positive and delay nonnegative");
            }
        }
    }
}
