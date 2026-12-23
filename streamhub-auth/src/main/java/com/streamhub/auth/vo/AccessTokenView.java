package com.streamhub.auth.vo;

/**
 * Body of login and refresh responses. The refresh token is never in the body: it travels only in an
 * HttpOnly cookie, so page scripts (and any XSS) cannot read it.
 */
public record AccessTokenView(String tokenType, String accessToken, long expiresIn) {
}
