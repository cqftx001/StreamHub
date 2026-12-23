package com.streamhub.auth.token;

import com.streamhub.auth.error.AuthErrorCode;
import com.streamhub.auth.error.AuthException;
import com.streamhub.common.redis.RedisKeys;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Redis record of the one access token that is currently valid for each login session.
 *
 * <p>Key {@code auth:session:{sessionId}} holds {@code accountId:tokenId}, with a TTL equal to the
 * session's remaining lifetime. Every authenticated request compares its JWT against this value, so
 * rotating or deleting it revokes the old access token immediately instead of waiting for it to expire.</p>
 *
 * <p>Redis Cluster: every operation touches exactly one key, so no hash-tag alignment is needed.
 * A missing key means "no valid access token": {@link #rotate} uses {@code SET XX} so a revoked
 * session can never be brought back by a late refresh.</p>
 */
@Component
public class SessionRegistry {


    private final StringRedisTemplate redis;
    private final Clock clock;

    public SessionRegistry(StringRedisTemplate redis, Clock clock) {
        this.redis = redis;
        this.clock = clock;
    }

    /** Registers the first access token of a new session. */
    public void register(long sessionId, long accountId, String tokenId, Instant sessionExpiresAt) {
        Boolean created = call(() -> redis.opsForValue()
                .setIfAbsent(key(sessionId), value(accountId, tokenId), ttl(sessionExpiresAt)));
        if (!Boolean.TRUE.equals(created)) {
            throw new IllegalStateException("Session is already registered: " + sessionId);
        }
    }

    /**
     * Replaces the current token id. Returns {@code false} when the session has no entry any more
     * (revoked or expired), in which case nothing is written.
     */
    public boolean rotate(long sessionId, long accountId, String newTokenId, Instant sessionExpiresAt) {
        Boolean replaced = call(() -> redis.opsForValue()
                .setIfPresent(key(sessionId), value(accountId, newTokenId), ttl(sessionExpiresAt)));
        return Boolean.TRUE.equals(replaced);
    }

    public boolean isCurrent(long sessionId, long accountId, String tokenId) {
        String current = call(() -> redis.opsForValue().get(key(sessionId)));
        return value(accountId, tokenId).equals(current);
    }

    public void revoke(long sessionId) {
        call(() -> redis.delete(key(sessionId)));
    }

    private Duration ttl(Instant sessionExpiresAt) {
        Duration ttl = Duration.between(clock.instant(), sessionExpiresAt);
        if (ttl.isNegative() || ttl.isZero()) {
            throw new AuthException(AuthErrorCode.INVALID_REFRESH_TOKEN);
        }
        return ttl;
    }

    private static String key(long sessionId) {
        return RedisKeys.authSession(sessionId);
    }

    private static String value(long accountId, String tokenId) {
        return accountId + ":" + tokenId;
    }

    private static <T> T call(java.util.function.Supplier<T> operation) {
        try {
            return operation.get();
        } catch (DataAccessException e) {
            // Fail closed: without Redis we cannot tell revoked tokens from valid ones.
            throw new AuthException(AuthErrorCode.AUTH_SERVICE_UNAVAILABLE);
        }
    }
}
