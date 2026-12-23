package com.streamhub.auth.token;

import com.nimbusds.jose.jwk.source.ImmutableSecret;
import com.streamhub.auth.config.AuthProperties;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtException;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;

import javax.crypto.SecretKey;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class AccessTokenIssuerTest {

    private static final String SECRET = "unit-test-secret-unit-test-secret-0123";
    private static final Instant NOW = Instant.parse("2026-12-20T00:00:00Z");

    private final SecretKey key = new SecretKeySpec(SECRET.getBytes(StandardCharsets.UTF_8), "HmacSHA256");
    private final AuthProperties properties =
            new AuthProperties(SECRET, "streamhub", Duration.ofMinutes(15), Duration.ofDays(30), null, null);
    private final AccessTokenIssuer issuer = new AccessTokenIssuer(
            new NimbusJwtEncoder(new ImmutableSecret<>(key)), properties, Clock.fixed(NOW, ZoneOffset.UTC));
    private final NimbusJwtDecoder decoder = NimbusJwtDecoder.withSecretKey(key).macAlgorithm(MacAlgorithm.HS256).build();

    @Test
    void writesAccountSessionAndTokenIdClaims() {
        AccessTokenIssuer.IssuedAccessToken token = issuer.issue(42L, 7L, NOW.plus(Duration.ofDays(30)));

        decoder.setJwtValidator(jwt -> org.springframework.security.oauth2.core.OAuth2TokenValidatorResult.success());
        Jwt jwt = decoder.decode(token.value());
        assertThat(jwt.getSubject()).isEqualTo("42");
        assertThat(jwt.getClaimAsString(AccessTokenIssuer.CLAIM_SESSION_ID)).isEqualTo("7");
        assertThat(jwt.getId()).isEqualTo(token.tokenId());
        assertThat(jwt.getExpiresAt()).isEqualTo(NOW.plus(Duration.ofMinutes(15)));
    }

    @Test
    void accessTokenNeverOutlivesItsSession() {
        Instant sessionEnd = NOW.plus(Duration.ofMinutes(5));
        assertThat(issuer.issue(1L, 1L, sessionEnd).expiresAt()).isEqualTo(sessionEnd);
    }

    @Test
    void tokenSignedWithAnotherKeyIsRejected() {
        SecretKey otherKey = new SecretKeySpec("another-secret-another-secret-0123456".getBytes(StandardCharsets.UTF_8), "HmacSHA256");
        AccessTokenIssuer forger = new AccessTokenIssuer(
                new NimbusJwtEncoder(new ImmutableSecret<>(otherKey)), properties, Clock.systemUTC());
        String forged = forger.issue(1L, 1L, Instant.now().plus(Duration.ofDays(1))).value();

        assertThatThrownBy(() -> decoder.decode(forged)).isInstanceOf(JwtException.class);
    }
}
