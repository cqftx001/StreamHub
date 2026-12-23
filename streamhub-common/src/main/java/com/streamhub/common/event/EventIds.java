package com.streamhub.common.event;

import java.util.UUID;

/** Generates event ids. */
public final class EventIds {

    private EventIds() {
    }

    public static String next() {
        return UUID.randomUUID().toString();
    }
}
