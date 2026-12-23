CREATE TABLE interaction_like_record (
    video_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    shard TINYINT UNSIGNED NOT NULL,
    status TINYINT NOT NULL,
    -- Redis mutation time, not the arrival time of a Kafka retry.
    event_at DATETIME(6) NOT NULL,
    PRIMARY KEY (video_id, user_id),
    INDEX idx_like_refill (video_id, shard, status, user_id),
    CHECK (status IN (0, 1) AND shard < 16)
) ENGINE = InnoDB;

CREATE TABLE interaction_video_counter (
    video_id BIGINT PRIMARY KEY,
    like_count BIGINT NOT NULL DEFAULT 0,
    comment_count BIGINT NOT NULL DEFAULT 0,
    favorite_count BIGINT NOT NULL DEFAULT 0,
    play_count BIGINT NOT NULL DEFAULT 0,
    like_updated_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    INDEX idx_like_updated (like_updated_at, video_id)
) ENGINE = InnoDB;

CREATE TABLE interaction_like_compensation (
    event_id CHAR(36) CHARACTER SET ascii PRIMARY KEY,
    video_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    delta TINYINT NOT NULL,
    occurred_at DATETIME(6) NOT NULL,
    next_attempt_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    INDEX idx_like_retry (next_attempt_at, event_id),
    INDEX idx_pending_video (video_id),
    CHECK (delta IN (-1, 1))
) ENGINE = InnoDB;
