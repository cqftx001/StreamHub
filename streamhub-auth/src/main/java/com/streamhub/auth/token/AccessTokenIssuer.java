package com.streamhub.auth.token;

import com.streamhub.auth.config.AuthProperties;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.time.Instant;
import java.util.UUID;

/**
 * Issues short-lived HS256 access tokens. Claims: {@code sub} = account id, {@code sid} = session id,
 * {@code jti} = token id (registered in {@link SessionRegistry}).
 */
@Component
public class AccessTokenIssuer {

    public static final String CLAIM_SESSION_ID = "sid";

    private final JwtEncoder jwtEncoder;
    private final AuthProperties properties;
    private final Clock clock;

    public AccessTokenIssuer(JwtEncoder jwtEncoder, AuthProperties properties, Clock clock) {
        this.jwtEncoder = jwtEncoder;
        this.properties = properties;
        this.clock = clock;
    }

    public IssuedAccessToken issue(long accountId, long sessionId, Instant sessionExpiresAt) {
        Instant now = clock.instant();
        Instant expiresAt = now.plus(properties.accessTokenTtl());
        if (expiresAt.isAfter(sessionExpiresAt)) {
            expiresAt = sessionExpiresAt;
        }
        String tokenId = UUID.randomUUID().toString();
        JwtClaimsSet claims = JwtClaimsSet.builder()
                .issuer(properties.issuer())
                .subject(Long.toString(accountId))
                .id(tokenId)
                .issuedAt(now)
                .expiresAt(expiresAt)
                .claim(CLAIM_SESSION_ID, Long.toString(sessionId))
                .build();
        JwsHeader header = JwsHeader.with(MacAlgorithm.HS256).build();
        String value = jwtEncoder.encode(JwtEncoderParameters.from(header, claims)).getTokenValue();
        return new IssuedAccessToken(value, tokenId, expiresAt);
    }

    public record IssuedAccessToken(String value, String tokenId, Instant expiresAt) {
    }
}
