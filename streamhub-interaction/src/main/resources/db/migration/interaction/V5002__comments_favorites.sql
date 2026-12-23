-- Comments (top-level + flat replies under one root), favorites, and "videos I liked".

CREATE TABLE interaction_comment (
    id BIGINT PRIMARY KEY,
    video_id BIGINT NOT NULL,
    user_id BIGINT NOT NULL,
    -- 0 for a top-level comment. A reply points at the top-level comment of its thread.
    root_id BIGINT NOT NULL,
    -- The comment this one answers: 0 for top-level, the root or another reply in the same thread.
    parent_id BIGINT NOT NULL,
    reply_to_user_id BIGINT NOT NULL DEFAULT 0,
    content VARCHAR(500) NOT NULL,
    -- 1 = visible, 0 = deleted (soft delete keeps reply threads consistent).
    status TINYINT NOT NULL DEFAULT 1,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    INDEX idx_comment_video (video_id, root_id, status, id),
    INDEX idx_comment_thread (root_id, status, id),
    CHECK (status IN (0, 1))
) ENGINE = InnoDB DEFAULT CHARSET = utf8mb4;

CREATE TABLE interaction_favorite (
    user_id BIGINT NOT NULL,
    video_id BIGINT NOT NULL,
    created_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    PRIMARY KEY (user_id, video_id),
    INDEX idx_favorite_video (video_id)
) ENGINE = InnoDB;

-- GET /users/me/likes reads the persisted relation newest first.
ALTER TABLE interaction_like_record ADD INDEX idx_user_likes (user_id, status, event_at, video_id);

-- When a comment or favorite count last changed. The worker scans it to recompute hot scores
-- (a scan instead of a new Kafka event). Like changes reach the worker through Kafka.
ALTER TABLE interaction_video_counter
    ADD COLUMN count_updated_at DATETIME(6) NULL,
    ADD INDEX idx_count_updated (count_updated_at, video_id);
