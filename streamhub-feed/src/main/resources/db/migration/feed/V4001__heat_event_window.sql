-- One immutable contribution per Kafka event. No viewer identity is needed to rebuild the ranking.
CREATE TABLE feed_heat_event (
    event_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    video_id BIGINT NOT NULL,
    weight DOUBLE NOT NULL,
    occurred_at_ms BIGINT NOT NULL,
    INDEX idx_heat_video_time (video_id, occurred_at_ms),
    INDEX idx_heat_expiry (occurred_at_ms)
) ENGINE=InnoDB;
