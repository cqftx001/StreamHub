package com.streamhub.auth.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

import java.time.Duration;

/**
 * {@code streamhub.auth.*} settings.
 *
 * @param jwtSecret      HMAC-SHA256 key for access tokens, at least 32 bytes
 * @param issuer         {@code iss} claim written into and required from access tokens
 * @param accessTokenTtl lifetime of an access token
 * @param sessionTtl     absolute lifetime of a login session; refresh tokens never outlive it
 * @param loginLimit     failed-login protection
 * @param refreshCookie  how the refresh token cookie is written
 */
@ConfigurationProperties("streamhub.auth")
public record AuthProperties(
        String jwtSecret,
        String issuer,
        Duration accessTokenTtl,
        Duration sessionTtl,
        LoginLimit loginLimit,
        RefreshCookie refreshCookie
) {

    public AuthProperties {
        if (jwtSecret == null || jwtSecret.getBytes(java.nio.charset.StandardCharsets.UTF_8).length < 32) {
            throw new IllegalArgumentException("streamhub.auth.jwt-secret must be at least 32 bytes");
        }
        issuer = issuer == null ? "streamhub" : issuer;
        accessTokenTtl = accessTokenTtl == null ? Duration.ofMinutes(15) : accessTokenTtl;
        sessionTtl = sessionTtl == null ? Duration.ofDays(30) : sessionTtl;
        loginLimit = loginLimit == null ? new LoginLimit(5, 50, Duration.ofMinutes(15)) : loginLimit;
        refreshCookie = refreshCookie == null ? new RefreshCookie(null, null, null, null) : refreshCookie;
    }

    /**
     * @param maxFailuresPerEmail failures allowed for one email inside the window
     * @param maxFailuresPerIp    failures allowed from one client IP inside the window
     * @param window              how long a failure counts
     */
    public record LoginLimit(int maxFailuresPerEmail, int maxFailuresPerIp, Duration window) {
    }

    /**
     * @param name     cookie name
     * @param path     only requests under this path carry the cookie (refresh and logout), not every API call
     * @param secure   send only over HTTPS. Browsers treat http://localhost as secure, so this can stay on in development
     * @param sameSite {@code Strict}: the browser never attaches the cookie to cross-site requests, which blocks CSRF on /refresh
     */
    public record RefreshCookie(String name, String path, Boolean secure, String sameSite) {
        public RefreshCookie {
            name = name == null ? "streamhub_refresh" : name;
            path = path == null ? "/api/v1/auth" : path;
            secure = secure == null ? Boolean.TRUE : secure;
            sameSite = sameSite == null ? "Strict" : sameSite;
        }
    }
}
