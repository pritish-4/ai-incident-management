CREATE TABLE IF NOT EXISTS payment_attempt (
    attempt_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
    currency CHAR(3) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    scenario ENUM('APPROVE', 'DECLINE', 'TIMEOUT_AFTER_APPROVAL') NOT NULL,
    status ENUM('PENDING', 'AUTHORIZED', 'DECLINED', 'VOIDED') NOT NULL
) ENGINE=InnoDB;
