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

CREATE TABLE IF NOT EXISTS incident_response_item (
    incident_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    item_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    kind ENUM('TASK', 'MITIGATION') NOT NULL,
    summary VARCHAR(500) CHARACTER SET utf8mb4 NOT NULL,
    status ENUM('OPEN', 'IN_PROGRESS', 'COMPLETED') NOT NULL,
    created_at DATETIME(6) NOT NULL,
    PRIMARY KEY (incident_id, item_id),
    INDEX response_items_by_creation (incident_id, created_at, item_id),
    FOREIGN KEY (incident_id) REFERENCES incident(incident_id)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS incident_commander_recommendation (
    incident_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    severity ENUM('LOW', 'MEDIUM', 'HIGH', 'CRITICAL') NOT NULL,
    impact_recorded BOOLEAN NOT NULL,
    open_seconds BIGINT UNSIGNED NOT NULL,
    linked_alert_count BIGINT UNSIGNED NOT NULL,
    reason VARCHAR(300) CHARACTER SET utf8mb4 NOT NULL,
    recommended_at DATETIME(6) NOT NULL,
    decision ENUM('APPROVED', 'DISMISSED'),
    decided_at DATETIME(6),
    FOREIGN KEY (incident_id) REFERENCES incident(incident_id),
    CHECK ((decision IS NULL) = (decided_at IS NULL))
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS incident_event (
    event_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    incident_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    event_type ENUM('CREATED', 'ALERT_LINKED', 'RESOLVED', 'TEAM_ASSIGNED', 'IMPACT_UPDATED',
                    'RESPONSE_ITEM_ADDED', 'RESPONSE_ITEM_STATUS_CHANGED', 'COMMANDER_RECOMMENDED',
                    'COMMANDER_RECOMMENDATION_APPROVED', 'COMMANDER_RECOMMENDATION_DISMISSED') NOT NULL,
    occurred_at DATETIME(6) NOT NULL,
    fingerprint CHAR(16) CHARACTER SET ascii COLLATE ascii_bin,
    starts_at CHAR(30) CHARACTER SET ascii COLLATE ascii_bin,
    assigned_team VARCHAR(64) CHARACTER SET ascii COLLATE ascii_bin,
    impact_summary VARCHAR(500) CHARACTER SET utf8mb4,
    response_item_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin,
    response_kind ENUM('TASK', 'MITIGATION'),
    response_summary VARCHAR(500) CHARACTER SET utf8mb4,
    response_status ENUM('OPEN', 'IN_PROGRESS', 'COMPLETED'),
    INDEX incident_timeline (incident_id, event_id),
    FOREIGN KEY (incident_id) REFERENCES incident(incident_id),
    CHECK ((event_type = 'ALERT_LINKED' AND fingerprint IS NOT NULL AND starts_at IS NOT NULL)
        OR (event_type <> 'ALERT_LINKED' AND fingerprint IS NULL AND starts_at IS NULL)),
    CONSTRAINT incident_event_response_payload CHECK (
        ((event_type = 'TEAM_ASSIGNED') = (assigned_team IS NOT NULL))
        AND ((event_type = 'IMPACT_UPDATED') = (impact_summary IS NOT NULL))
    ),
    CONSTRAINT incident_event_response_item_payload CHECK (
        ((event_type IN ('RESPONSE_ITEM_ADDED', 'RESPONSE_ITEM_STATUS_CHANGED')) = (response_item_id IS NOT NULL))
        AND ((response_item_id IS NULL) = (response_kind IS NULL))
        AND ((response_item_id IS NULL) = (response_summary IS NULL))
        AND ((response_item_id IS NULL) = (response_status IS NULL))
    )
) ENGINE=InnoDB;

-- Each ALTER statement is atomic. On subsequent startup only missing upgrades run.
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

SET @incident_event_items_upgrade = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
        WHERE table_schema = DATABASE() AND table_name = 'incident_event' AND column_name = 'response_item_id'),
    'DO 0',
    'ALTER TABLE incident_event
        MODIFY COLUMN event_type ENUM(''CREATED'', ''ALERT_LINKED'', ''RESOLVED'', ''TEAM_ASSIGNED'', ''IMPACT_UPDATED'',
                                     ''RESPONSE_ITEM_ADDED'', ''RESPONSE_ITEM_STATUS_CHANGED'') NOT NULL,
        ADD COLUMN response_item_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin,
        ADD COLUMN response_kind ENUM(''TASK'', ''MITIGATION''),
        ADD COLUMN response_summary VARCHAR(500) CHARACTER SET utf8mb4,
        ADD COLUMN response_status ENUM(''OPEN'', ''IN_PROGRESS'', ''COMPLETED''),
        ADD CONSTRAINT incident_event_response_item_payload CHECK (
            ((event_type IN (''RESPONSE_ITEM_ADDED'', ''RESPONSE_ITEM_STATUS_CHANGED'')) = (response_item_id IS NOT NULL))
            AND ((response_item_id IS NULL) = (response_kind IS NULL))
            AND ((response_item_id IS NULL) = (response_summary IS NULL))
            AND ((response_item_id IS NULL) = (response_status IS NULL))
        )'
);
PREPARE incident_event_items_upgrade FROM @incident_event_items_upgrade;
EXECUTE incident_event_items_upgrade;
DEALLOCATE PREPARE incident_event_items_upgrade;

SET @incident_event_commander_upgrade = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
        WHERE table_schema = DATABASE() AND table_name = 'incident_event' AND column_name = 'event_type'
        AND LOCATE('COMMANDER_RECOMMENDATION_DISMISSED', UPPER(column_type)) > 0),
    'DO 0',
    'ALTER TABLE incident_event
        MODIFY COLUMN event_type ENUM(''CREATED'', ''ALERT_LINKED'', ''RESOLVED'', ''TEAM_ASSIGNED'', ''IMPACT_UPDATED'',
                                     ''RESPONSE_ITEM_ADDED'', ''RESPONSE_ITEM_STATUS_CHANGED'',
                                     ''COMMANDER_RECOMMENDED'', ''COMMANDER_RECOMMENDATION_APPROVED'',
                                     ''COMMANDER_RECOMMENDATION_DISMISSED'') NOT NULL'
);
PREPARE incident_event_commander_upgrade FROM @incident_event_commander_upgrade;
EXECUTE incident_event_commander_upgrade;
DEALLOCATE PREPARE incident_event_commander_upgrade;

CREATE TABLE IF NOT EXISTS incident_notification_outbox (
    event_id BIGINT AUTO_INCREMENT PRIMARY KEY,
    incident_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    occurred_at DATETIME(6) NOT NULL,
    published_at DATETIME(6),
    retry_at DATETIME(6),
    INDEX pending_notification_events (published_at, event_id),
    FOREIGN KEY (incident_id) REFERENCES incident_commander_recommendation(incident_id)
) ENGINE=InnoDB;

SET @notification_publisher_upgrade = IF(
    EXISTS (SELECT 1 FROM information_schema.columns
        WHERE table_schema = DATABASE() AND table_name = 'incident_notification_outbox' AND column_name = 'published_at'),
    'DO 0',
    'ALTER TABLE incident_notification_outbox
        ADD COLUMN published_at DATETIME(6),
        ADD COLUMN retry_at DATETIME(6),
        ADD INDEX pending_notification_events (published_at, event_id)'
);
PREPARE notification_publisher_upgrade FROM @notification_publisher_upgrade;
EXECUTE notification_publisher_upgrade;
DEALLOCATE PREPARE notification_publisher_upgrade;
