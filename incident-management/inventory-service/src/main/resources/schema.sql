CREATE TABLE IF NOT EXISTS product_stock (
    product_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    available_quantity INT NOT NULL CHECK (available_quantity >= 0)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS inventory_reservation (
    order_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    product_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    quantity INT NOT NULL CHECK (quantity > 0),
    status ENUM('PENDING', 'RESERVED', 'REJECTED', 'COMMITTED', 'RELEASED') NOT NULL
) ENGINE=InnoDB;

-- Upgrade databases created before commit and release were supported.
SET @reservation_status_upgrade = IF(
    EXISTS (
        SELECT 1 FROM information_schema.columns
        WHERE table_schema = DATABASE() AND table_name = 'inventory_reservation'
          AND column_name = 'status' AND column_type = 'enum(''PENDING'',''RESERVED'',''REJECTED'')'
    ),
    'ALTER TABLE inventory_reservation MODIFY COLUMN status ENUM(''PENDING'',''RESERVED'',''REJECTED'',''COMMITTED'',''RELEASED'') NOT NULL, ALGORITHM=INSTANT',
    'DO 0'
);
PREPARE reservation_status_upgrade FROM @reservation_status_upgrade;
EXECUTE reservation_status_upgrade;
DEALLOCATE PREPARE reservation_status_upgrade;
