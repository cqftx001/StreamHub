package com.streamhub.auth.security;

import com.streamhub.auth.error.AuthException;
import com.streamhub.auth.token.AccessTokenIssuer;
import com.streamhub.auth.token.SessionRegistry;
import org.springframework.security.authentication.AuthenticationServiceException;
import org.springframework.security.oauth2.core.OAuth2Error;
import org.springframework.security.oauth2.core.OAuth2ErrorCodes;
import org.springframework.security.oauth2.core.OAuth2TokenValidator;
import org.springframework.security.oauth2.core.OAuth2TokenValidatorResult;
import org.springframework.security.oauth2.jwt.Jwt;

/**
 * Rejects a correctly signed, unexpired JWT that is no longer the current token of its session
 * (rotated by a refresh, or revoked by logout or reuse detection).
 */
public class SessionRegistryValidator implements OAuth2TokenValidator<Jwt> {

    private static final OAuth2Error REVOKED =
            new OAuth2Error(OAuth2ErrorCodes.INVALID_TOKEN, "Access token has been revoked", null);

    private final SessionRegistry sessionRegistry;

    public SessionRegistryValidator(SessionRegistry sessionRegistry) {
        this.sessionRegistry = sessionRegistry;
    }

    @Override
    public OAuth2TokenValidatorResult validate(Jwt jwt) {
        try {
            long accountId = Long.parseLong(jwt.getSubject());
            long sessionId = Long.parseLong(jwt.getClaimAsString(AccessTokenIssuer.CLAIM_SESSION_ID));
            return sessionRegistry.isCurrent(sessionId, accountId, jwt.getId())
                    ? OAuth2TokenValidatorResult.success()
                    : OAuth2TokenValidatorResult.failure(REVOKED);
        } catch (NumberFormatException | NullPointerException e) {
            return OAuth2TokenValidatorResult.failure(REVOKED);
        } catch (AuthException e) {
            // Redis unavailable: surface as a service problem (503), not as a bad token (401).
            throw new AuthenticationServiceException("Session registry unavailable", e);
        }
    }
}
