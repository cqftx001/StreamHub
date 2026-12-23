package com.streamhub.interaction.service;

import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;

/**
 * Raised inside the transaction that changed a comment or favorite count. {@link CounterService} drops
 * its cached counters after commit. The hot score needs nothing from here: the worker scans
 * {@code count_updated_at} in the counter table.
 */
@Component
public class CountChanges {

    public record Changed(long videoId) {
    }

    private final ApplicationEventPublisher local;

    public CountChanges(ApplicationEventPublisher local) {
        this.local = local;
    }

    public void changed(long videoId) {
        local.publishEvent(new Changed(videoId));
    }
}
