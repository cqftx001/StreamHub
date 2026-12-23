package com.streamhub.auth.entity;

public enum RefreshTokenStatus {
    /** Can be exchanged once. */
    ACTIVE,
    /** Already exchanged. Presenting it again means the token leaked: the whole session is revoked. */
    USED,
    /** Invalidated because its session was revoked. */
    REVOKED
}
