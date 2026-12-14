CREATE TABLE IF NOT EXISTS checkout_order (
    order_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    request_key CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL UNIQUE,
    product_id CHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    quantity INT NOT NULL CHECK (quantity > 0),
    amount_minor BIGINT NOT NULL CHECK (amount_minor > 0),
    currency CHAR(3) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    scenario ENUM('APPROVE', 'DECLINE', 'TIMEOUT_AFTER_APPROVAL') NOT NULL,
    step ENUM('RESERVE', 'AUTHORIZE', 'COMMIT', 'RELEASE', 'VOID',
              'CONFIRMED', 'CANCELLED', 'NEEDS_ATTENTION') NOT NULL,
    reason VARCHAR(48) CHARACTER SET ascii COLLATE ascii_bin,
    revision BIGINT NOT NULL DEFAULT 0,
    next_action_at DATETIME(6),
    INDEX checkout_due (next_action_at, order_id)
) ENGINE=InnoDB;
