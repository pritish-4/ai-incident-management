CREATE TABLE IF NOT EXISTS notification (
    event_id VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    event_type ENUM('ALERT_FIRING', 'COMMANDER_RECOMMENDATION_APPROVED') NOT NULL,
    subject_ref VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    alert_start VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin,
    occurred_at VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    recipient VARCHAR(254) CHARACTER SET ascii NOT NULL,
    attempt_count BIGINT NOT NULL DEFAULT 0,
    next_attempt_at DATETIME(6) NOT NULL,
    delivered_at DATETIME(6),
    INDEX pending_delivery (delivered_at, next_attempt_at, event_id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS notification_attempt (
    event_id VARCHAR(40) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    attempt_no BIGINT NOT NULL,
    started_at DATETIME(6) NOT NULL,
    finished_at DATETIME(6),
    status ENUM('SENDING', 'DELIVERED', 'RETRY', 'UNKNOWN') NOT NULL,
    http_status SMALLINT UNSIGNED,
    PRIMARY KEY (event_id, attempt_no),
    FOREIGN KEY (event_id) REFERENCES notification(event_id)
) ENGINE=InnoDB;
