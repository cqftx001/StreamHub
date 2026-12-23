-- Only verified, fully processed files enter the reusable media catalogue.
CREATE TABLE video_media_file (
    md5 CHAR(32) CHARACTER SET ascii PRIMARY KEY,
    size_bytes BIGINT NOT NULL,
    object_key VARCHAR(255) NOT NULL,
    playback_key VARCHAR(255) NOT NULL,
    cover_key VARCHAR(255) NOT NULL,
    duration_seconds INT NOT NULL
) ENGINE = InnoDB;

CREATE TABLE video_info (
    id BIGINT PRIMARY KEY,
    author_id BIGINT NOT NULL,
    title VARCHAR(120) NOT NULL,
    md5 CHAR(32) CHARACTER SET ascii NOT NULL,
    size_bytes BIGINT NOT NULL,
    object_key VARCHAR(255) NOT NULL,
    upload_id VARCHAR(1024),
    status VARCHAR(20) NOT NULL,
    published_at DATETIME(3),
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    -- Stable event id across retries. NULL next_dispatch_at means no pending publication.
    event_id CHAR(36) NOT NULL,
    next_dispatch_at DATETIME(3),
    lease_token CHAR(36),
    lease_until DATETIME(3),
    INDEX idx_video_dispatch (status, next_dispatch_at),
    INDEX idx_video_author (author_id, status, published_at, id),
    CHECK (status IN ('UPLOADING','TRANSCODING','PUBLISHED','FAILED'))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;
