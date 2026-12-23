package com.streamhub.transcoder.service;

import java.io.IOException;

/** Terminal failure for this input, distinct from local I/O and service outages. */
final class InvalidMediaException extends IOException {
    InvalidMediaException(String message) {
        super(message);
    }
}
