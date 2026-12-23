package com.streamhub.auth.security;

import com.streamhub.auth.config.AuthProperties;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;

/**
 * Writes and clears the refresh-token cookie: HttpOnly (no JavaScript access), Secure, SameSite=Strict,
 * and scoped to the auth path so ordinary API calls do not carry it.
 */
@Component
public class RefreshCookieWriter {

    private final AuthProperties.RefreshCookie cookie;
    private final Clock clock;

    public RefreshCookieWriter(AuthProperties properties, Clock clock) {
        this.cookie = properties.refreshCookie();
        this.clock = clock;
    }

    public String cookieName() {
        return cookie.name();
    }

    public void write(HttpServletResponse response, String refreshToken, Instant expiresAt) {
        Duration maxAge = Duration.between(clock.instant(), expiresAt);
        response.addHeader(HttpHeaders.SET_COOKIE, build(refreshToken, maxAge.isNegative() ? Duration.ZERO : maxAge));
    }

    public void clear(HttpServletResponse response) {
        response.addHeader(HttpHeaders.SET_COOKIE, build("", Duration.ZERO));
    }

    private String build(String value, Duration maxAge) {
        return ResponseCookie.from(cookie.name(), value)
                .httpOnly(true)
                .secure(cookie.secure())
                .sameSite(cookie.sameSite())
                .path(cookie.path())
                .maxAge(maxAge)
                .build()
                .toString();
    }
}
