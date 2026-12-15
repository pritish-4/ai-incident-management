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
