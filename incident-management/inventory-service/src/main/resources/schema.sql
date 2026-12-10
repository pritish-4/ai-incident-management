CREATE TABLE IF NOT EXISTS product_stock (
    product_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    available_quantity INT NOT NULL CHECK (available_quantity >= 0)
) ENGINE=InnoDB;

CREATE TABLE IF NOT EXISTS inventory_reservation (
    order_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin PRIMARY KEY,
    product_id VARCHAR(36) CHARACTER SET ascii COLLATE ascii_bin NOT NULL,
    quantity INT NOT NULL CHECK (quantity > 0),
    status ENUM('PENDING', 'RESERVED', 'REJECTED') NOT NULL
) ENGINE=InnoDB;
