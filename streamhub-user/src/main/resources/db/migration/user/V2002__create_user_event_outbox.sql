-- Rows live until Kafka acknowledges delivery. The sequence orders each topic/key pair.
CREATE TABLE user_event_outbox (
    id BIGINT AUTO_INCREMENT PRIMARY KEY,
    topic VARCHAR(64) NOT NULL,
    partition_key VARCHAR(32) NOT NULL,
    event_type VARCHAR(64) NOT NULL,
    payload JSON NOT NULL,
    retry_at DATETIME(3) NOT NULL DEFAULT CURRENT_TIMESTAMP(3),
    INDEX idx_user_event_due (retry_at, id),
    INDEX idx_user_event_order (topic, partition_key, id)
) ENGINE = InnoDB;
