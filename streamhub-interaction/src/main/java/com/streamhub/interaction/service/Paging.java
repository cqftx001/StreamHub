package com.streamhub.interaction.service;

import com.streamhub.interaction.error.InteractionErrorCode;
import com.streamhub.interaction.error.InteractionException;

final class Paging {
    static final int MAX_SIZE = 50;

    private Paging() {
    }

    static void checkSize(int size) {
        if (size < 1 || size > MAX_SIZE) {
            throw invalid();
        }
    }

    /** A positive id cursor, or {@code fallback} when absent. */
    static long idCursor(String cursor, long fallback) {
        if (cursor == null || cursor.isEmpty()) {
            return fallback;
        }
        try {
            long value = Long.parseLong(cursor);
            if (value > 0) {
                return value;
            }
        } catch (NumberFormatException ignored) {
            // fall through
        }
        throw invalid();
    }

    static InteractionException invalid() {
        return new InteractionException(InteractionErrorCode.INVALID_PAGE);
    }
}
