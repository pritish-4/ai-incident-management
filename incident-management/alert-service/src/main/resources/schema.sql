CREATE TABLE IF NOT EXISTS alert_episode (
    fingerprint CHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    starts_at CHAR(30) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    alert_name VARCHAR(128) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    service VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin,
    severity VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin,
    status ENUM('FIRING', 'RESOLVED') NOT NULL,
    resolved_at CHAR(30) CHARACTER SET ascii COLLATE ascii_bin,
    received_at DATETIME(6) NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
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
