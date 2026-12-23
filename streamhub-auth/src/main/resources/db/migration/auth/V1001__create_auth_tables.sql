-- Auth module tables. All timestamps are UTC.

CREATE TABLE auth_account (
    id            BIGINT       NOT NULL COMMENT 'Snowflake id (MyBatis-Plus ASSIGN_ID)',
    email         VARCHAR(254) NOT NULL COMMENT 'Normalized: trimmed and lower-cased',
    password_hash VARCHAR(100) NOT NULL COMMENT 'BCrypt',
    status        VARCHAR(16)  NOT NULL DEFAULT 'ACTIVE' COMMENT 'ACTIVE / DISABLED',
    created_at    DATETIME(3)  NOT NULL,
    updated_at    DATETIME(3)  NOT NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_auth_account_email (email)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'Login identity';

-- One row per login (device). The session row is the lock that serializes every change
-- to its refresh-token chain: refresh and logout both SELECT ... FOR UPDATE it first.
CREATE TABLE auth_session (
    id                BIGINT       NOT NULL,
    account_id        BIGINT       NOT NULL,
    status            VARCHAR(16)  NOT NULL COMMENT 'ACTIVE / REVOKED',
    revoke_reason     VARCHAR(32)  NULL COMMENT 'LOGOUT / REFRESH_TOKEN_REUSE',
    client_ip         VARCHAR(45)  NULL,
    user_agent        VARCHAR(255) NULL,
    created_at        DATETIME(3)  NOT NULL,
    last_refreshed_at DATETIME(3)  NULL,
    expires_at        DATETIME(3)  NOT NULL COMMENT 'Absolute lifetime; refresh does not extend it',
    revoked_at        DATETIME(3)  NULL,
    PRIMARY KEY (id),
    KEY idx_auth_session_account (account_id, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'Login session';

-- Refresh tokens are single use. Only the SHA-256 of the token is stored.
CREATE TABLE auth_refresh_token (
    id          BIGINT      NOT NULL,
    session_id  BIGINT      NOT NULL,
    token_hash  CHAR(64)    NOT NULL COMMENT 'Hex SHA-256 of the opaque token',
    status      VARCHAR(16) NOT NULL COMMENT 'ACTIVE / USED / REVOKED',
    created_at  DATETIME(3) NOT NULL,
    expires_at  DATETIME(3) NOT NULL,
    used_at     DATETIME(3) NULL,
    PRIMARY KEY (id),
    UNIQUE KEY uk_auth_refresh_token_hash (token_hash),
    KEY idx_auth_refresh_token_session (session_id, status)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4 COMMENT = 'Single-use refresh token';
