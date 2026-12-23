package com.streamhub.auth.service;

import java.time.Instant;

/** Result of login or refresh, before the controller splits it into the response body and the cookie. */
public record IssuedTokens(String accessToken, long accessTokenExpiresIn,
                           String refreshToken, Instant refreshTokenExpiresAt) {
}
