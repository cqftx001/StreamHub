CREATE TABLE user_profile (
    user_id BIGINT PRIMARY KEY,
    nickname VARCHAR(40) NOT NULL,
    bio VARCHAR(200) NOT NULL DEFAULT '',
    avatar_url VARCHAR(512)
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE user_stat (
    user_id BIGINT PRIMARY KEY,
    follower_count BIGINT UNSIGNED NOT NULL DEFAULT 0,
    following_count BIGINT UNSIGNED NOT NULL DEFAULT 0,
    fanout_mode ENUM('PUSH', 'PULL') NOT NULL DEFAULT 'PUSH',
    upgrade_requested BOOLEAN NOT NULL DEFAULT FALSE
) ENGINE = InnoDB;

CREATE TABLE user_follow (
    follower_id BIGINT NOT NULL,
    followee_id BIGINT NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (follower_id, followee_id),
    INDEX idx_followers (followee_id, follower_id),
    CHECK (follower_id <> followee_id)
) ENGINE = InnoDB;
