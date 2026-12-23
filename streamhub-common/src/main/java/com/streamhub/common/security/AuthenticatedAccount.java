package com.streamhub.common.security;

/**
 * The caller of an authenticated request. Any module can receive it in a controller with
 * {@code @AuthenticationPrincipal AuthenticatedAccount account} without depending on the auth module.
 *
 * @param accountId the account id
 * @param sessionId the login session the access token belongs to
 */
public record AuthenticatedAccount(long accountId, long sessionId) {
}
