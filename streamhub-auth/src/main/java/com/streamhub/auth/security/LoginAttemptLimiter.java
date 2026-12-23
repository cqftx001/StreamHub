package com.streamhub.auth.security;

import com.streamhub.auth.config.AuthProperties;
import com.streamhub.auth.error.AuthErrorCode;
import com.streamhub.auth.error.AuthException;
import com.streamhub.auth.token.Sha256;
import com.streamhub.common.redis.RedisKeys;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.util.List;

/**
 * Counts failed logins per email and per client IP in fixed windows.
 *
 * <p>The two counters are checked with separate single-key commands rather than one multi-key
 * script, because the keys hash to different slots in Redis Cluster. The email is stored hashed so
 * Redis never holds a list of addresses.</p>
 */
@Component
public class LoginAttemptLimiter {


    /** INCR, and start the window on the first failure. Atomic, so the key can never be left without a TTL. */
    private static final RedisScript<Long> INCREMENT_IN_WINDOW = RedisScript.of("""
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then
                redis.call('PEXPIRE', KEYS[1], ARGV[1])
            end
            return count
            """, Long.class);

    private final StringRedisTemplate redis;
    private final AuthProperties.LoginLimit limit;

    public LoginAttemptLimiter(StringRedisTemplate redis, AuthProperties properties) {
        this.redis = redis;
        this.limit = properties.loginLimit();
    }

    public void assertAllowed(String email, String clientIp) {
        if (count(emailKey(email)) >= limit.maxFailuresPerEmail()
                || (clientIp != null && count(ipKey(clientIp)) >= limit.maxFailuresPerIp())) {
            throw new AuthException(AuthErrorCode.TOO_MANY_LOGIN_ATTEMPTS);
        }
    }

    public void recordFailure(String email, String clientIp) {
        increment(emailKey(email));
        if (clientIp != null) {
            increment(ipKey(clientIp));
        }
    }

    /** A successful login clears the email counter. The IP counter is kept, so one IP cannot reset it with its own account. */
    public void reset(String email) {
        try {
            redis.delete(emailKey(email));
        } catch (DataAccessException e) {
            throw new AuthException(AuthErrorCode.AUTH_SERVICE_UNAVAILABLE);
        }
    }

    private long count(String key) {
        try {
            String value = redis.opsForValue().get(key);
            return value == null ? 0 : Long.parseLong(value);
        } catch (DataAccessException e) {
            throw new AuthException(AuthErrorCode.AUTH_SERVICE_UNAVAILABLE);
        }
    }

    private void increment(String key) {
        try {
            redis.execute(INCREMENT_IN_WINDOW, List.of(key), Long.toString(limit.window().toMillis()));
        } catch (DataAccessException e) {
            throw new AuthException(AuthErrorCode.AUTH_SERVICE_UNAVAILABLE);
        }
    }

    private static String emailKey(String email) {
        return RedisKeys.loginFailByEmail(Sha256.hex(email));
    }

    private static String ipKey(String clientIp) {
        return RedisKeys.loginFailByIp(clientIp);
    }
}
