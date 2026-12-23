package com.streamhub.common.event;

import java.time.Instant;

/**
 * Published by the auth module when an account is created. Other modules (e.g. user, to create the
 * profile and user_stat rows) listen with {@code @TransactionalEventListener(phase = AFTER_COMMIT)}.
 */
public record AccountRegisteredEvent(long accountId, String email, Instant registeredAt) {
}
