CREATE TABLE IF NOT EXISTS alert_episode (
    fingerprint CHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    starts_at CHAR(30) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    alert_name VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    service VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin,
    severity VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin,
    status ENUM('FIRING', 'RESOLVED') NOT NULL,
    resolved_at CHAR(30) CHARACTER SET ascii COLLATE ascii_bin,
    received_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    first_delivery_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin,
    PRIMARY KEY (fingerprint, starts_at),
    INDEX alert_recent (received_at, fingerprint, starts_at)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS alert_triage (
    fingerprint CHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    starts_at CHAR(30) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    acknowledged_at DATETIME(6) NOT NULL,
    dismissed_at DATETIME(6),
    dismissal_reason ENUM('DUPLICATE', 'EXPECTED', 'NO_ACTION_NEEDED'),
    PRIMARY KEY (fingerprint, starts_at),
    FOREIGN KEY (fingerprint, starts_at) REFERENCES alert_episode(fingerprint, starts_at) ON DELETE CASCADE,
    CONSTRAINT dismissal_details CHECK ((dismissed_at IS NULL) = (dismissal_reason IS NULL))
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS alert_notification_outbox (
    event_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    fingerprint CHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    starts_at CHAR(30) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    occurred_at DATETIME(6) NOT NULL,
    published_at DATETIME(6),
    retry_at DATETIME(6),
    INDEX pending_notification_events (published_at, event_id),
    UNIQUE (fingerprint, starts_at),
    FOREIGN KEY (fingerprint, starts_at) REFERENCES alert_episode(fingerprint, starts_at) ON DELETE CASCADE
) ENGINE=InnoDB;

SET @alert_first_delivery_upgrade = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
        WHERE table_schema = DATABASE() AND table_name = 'alert_episode' AND column_name = 'first_delivery_id'),
    'DO 0',
    'ALTER TABLE alert_episode ADD COLUMN first_delivery_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin'
);
PREPARE alert_first_delivery_upgrade FROM @alert_first_delivery_upgrade;
EXECUTE alert_first_delivery_upgrade;
DEALLOCATE PREPARE alert_first_delivery_upgrade;

SET @notification_publisher_upgrade = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
        WHERE table_schema = DATABASE() AND table_name = 'alert_notification_outbox' AND column_name = 'published_at'),
    'DO 0',
    'ALTER TABLE alert_notification_outbox
        ADD COLUMN published_at DATETIME(6),
        ADD COLUMN retry_at DATETIME(6),
        ADD INDEX pending_notification_events (published_at, event_id)'
);
PREPARE notification_publisher_upgrade FROM @notification_publisher_upgrade;
EXECUTE notification_publisher_upgrade;
DEALLOCATE PREPARE notification_publisher_upgrade;
