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
    created_at DATETIME(6),
    INDEX checkout_due (next_action_at, order_id)
) ENGINE=InnoDB;

-- Add the timestamp to Orders schemas created before monitoring was introduced.
SET @orders_created_at_upgrade = IF(
    EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = DATABASE() AND table_name = 'checkout_order' AND column_name = 'created_at'
    ),
    'DO 0',
    'ALTER TABLE checkout_order ADD COLUMN created_at DATETIME(6)'
);
PREPARE orders_created_at_upgrade FROM @orders_created_at_upgrade;
EXECUTE orders_created_at_upgrade;
DEALLOCATE PREPARE orders_created_at_upgrade;

UPDATE checkout_order SET created_at = UTC_TIMESTAMP(6)
WHERE created_at IS NULL AND next_action_at IS NOT NULL;
