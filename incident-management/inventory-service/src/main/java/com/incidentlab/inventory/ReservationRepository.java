package com.incidentlab.inventory;

import com.incidentlab.inventory.Reservation.Status;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class ReservationRepository {
    private final JdbcClient jdbc;

    ReservationRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    void insertPendingIfAbsent(UUID orderId, UUID productId, int quantity) {
        // The unique order ID serializes concurrent submissions of the same order.
        jdbc.sql("""
                INSERT INTO inventory_reservation (order_id, product_id, quantity, status)
                VALUES (:orderId, :productId, :quantity, 'PENDING')
                ON DUPLICATE KEY UPDATE order_id = order_id
                """)
                .param("orderId", orderId.toString())
                .param("productId", productId.toString())
                .param("quantity", quantity)
                .update();
    }

    boolean deductStockIfAvailable(UUID productId, int quantity) {
        // InnoDB locks the stock row and checks the quantity as part of the update.
        int updated = jdbc.sql("""
                UPDATE product_stock SET available_quantity = available_quantity - :quantity
                WHERE product_id = :productId AND available_quantity >= :quantity
                """)
                .param("productId", productId.toString())
                .param("quantity", quantity)
                .update();
        return updated == 1;
    }

    boolean restoreStock(UUID productId, int quantity) {
        int updated = jdbc.sql("""
                UPDATE product_stock SET available_quantity = available_quantity + :quantity
                WHERE product_id = :productId
                """)
                .param("productId", productId.toString())
                .param("quantity", quantity)
                .update();
        return updated == 1;
    }

    Optional<Reservation> find(UUID orderId) {
        return find(orderId, false);
    }

    Optional<Reservation> findForUpdate(UUID orderId) {
        return find(orderId, true);
    }

    void updateStatus(UUID orderId, Status status) {
        jdbc.sql("UPDATE inventory_reservation SET status = :status WHERE order_id = :orderId")
                .param("status", status.name())
                .param("orderId", orderId.toString())
                .update();
    }

    private Optional<Reservation> find(UUID orderId, boolean lock) {
        String sql = """
                SELECT product_id, quantity, status
                FROM inventory_reservation WHERE order_id = :orderId
                """;
        return jdbc.sql(lock ? sql + " FOR UPDATE" : sql)
                .param("orderId", orderId.toString())
                .query((rs, rowNum) -> new Reservation(orderId, UUID.fromString(rs.getString("product_id")),
                        rs.getInt("quantity"), Status.valueOf(rs.getString("status"))))
                .optional();
    }
}
