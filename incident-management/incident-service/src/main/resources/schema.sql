CREATE TABLE IF NOT EXISTS incident (
    incident_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    request_key CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    title VARCHAR(120) CHARACTER SET utf8mb4 NOT NULL,
    severity ENUM('LOW', 'MEDIUM', 'HIGH', 'CRITICAL') NOT NULL,
    status ENUM('OPEN', 'RESOLVED') NOT NULL,
    source_fingerprint CHAR(16) CHARACTER SET ascii COLLATE ascii_bin,
    source_starts_at CHAR(30) CHARACTER SET ascii COLLATE ascii_bin,
    created_at DATETIME(6) NOT NULL,
    resolved_at DATETIME(6),
    assigned_team VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin,
    impact_summary VARCHAR(500) CHARACTER SET utf8mb4,
    INDEX recent_incidents (created_at, incident_id),
    CHECK ((source_fingerprint IS NULL) = (source_starts_at IS NULL)),
    CHECK ((status = 'RESOLVED') = (resolved_at IS NOT NULL))
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS incident_alert (
    fingerprint CHAR(16) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    starts_at CHAR(30) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    incident_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    PRIMARY KEY (fingerprint, starts_at),
    INDEX linked_alerts (incident_id, fingerprint, starts_at),
    FOREIGN KEY (incident_id) REFERENCES incident(incident_id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS incident_event (
    event_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    incident_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_type ENUM('CREATED', 'ALERT_LINKED', 'RESOLVED', 'TEAM_ASSIGNED', 'IMPACT_UPDATED') NOT NULL,
    occurred_at DATETIME(6) NOT NULL,
    fingerprint CHAR(16) CHARACTER SET ascii COLLATE ascii_bin,
    starts_at CHAR(30) CHARACTER SET ascii COLLATE ascii_bin,
    assigned_team VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin,
    impact_summary VARCHAR(500) CHARACTER SET utf8mb4,
    INDEX incident_timeline (incident_id, event_id),
    FOREIGN KEY (incident_id) REFERENCES incident(incident_id),
    CHECK ((event_type = 'ALERT_LINKED' AND fingerprint IS NOT NULL AND starts_at IS NOT NULL)
        OR (event_type <> 'ALERT_LINKED' AND fingerprint IS NULL AND starts_at IS NULL)),
    CONSTRAINT incident_event_response_payload CHECK (
        ((event_type = 'TEAM_ASSIGNED') = (assigned_team IS NOT NULL))
        AND ((event_type = 'IMPACT_UPDATED') = (impact_summary IS NOT NULL))
    )
) ENGINE=InnoDB;

-- Both ALTER statements are atomic. On subsequent startup only missing upgrades run.
SET @incident_response_upgrade = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
        WHERE table_schema = DATABASE() AND table_name = 'incident' AND column_name = 'assigned_team'),
    'DO 0',
    'ALTER TABLE incident
        ADD COLUMN assigned_team VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin,
        ADD COLUMN impact_summary VARCHAR(500) CHARACTER SET utf8mb4'
);
PREPARE incident_response_upgrade FROM @incident_response_upgrade;
EXECUTE incident_response_upgrade;
DEALLOCATE PREPARE incident_response_upgrade;

SET @incident_event_upgrade = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
        WHERE table_schema = DATABASE() AND table_name = 'incident_event' AND column_name = 'assigned_team'),
    'DO 0',
    'ALTER TABLE incident_event
        MODIFY COLUMN event_type ENUM(''CREATED'', ''ALERT_LINKED'', ''RESOLVED'', ''TEAM_ASSIGNED'', ''IMPACT_UPDATED'') NOT NULL,
        ADD COLUMN assigned_team VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin,
        ADD COLUMN impact_summary VARCHAR(500) CHARACTER SET utf8mb4,
        ADD CONSTRAINT incident_event_response_payload CHECK (
            ((event_type = ''TEAM_ASSIGNED'') = (assigned_team IS NOT NULL))
            AND ((event_type = ''IMPACT_UPDATED'') = (impact_summary IS NOT NULL))
        )'
);
PREPARE incident_event_upgrade FROM @incident_event_upgrade;
EXECUTE incident_event_upgrade;
DEALLOCATE PREPARE incident_event_upgrade;
