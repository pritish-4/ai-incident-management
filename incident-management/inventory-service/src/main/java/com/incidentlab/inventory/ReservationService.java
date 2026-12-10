package com.incidentlab.inventory;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReservationService {
    private final JdbcClient jdbc;

    public ReservationService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public Reservation reserve(UUID orderId, UUID productId, int quantity) {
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

        Reservation current = load(orderId, true);

        if (!current.productId().equals(productId) || current.quantity() != quantity) {
            throw new ReservationConflictException("This order ID already has a reservation request with different details.");
        }
        if (current.status() != Status.PENDING) {
            return current;
        }

        // InnoDB locks the stock row and checks the quantity as part of the update.
        int updated = jdbc.sql("""
                UPDATE product_stock SET available_quantity = available_quantity - :quantity
                WHERE product_id = :productId AND available_quantity >= :quantity
                """)
                .param("productId", productId.toString())
                .param("quantity", quantity)
                .update();

        return setStatus(current, updated == 1 ? Status.RESERVED : Status.REJECTED);
    }

    public Reservation get(UUID orderId) {
        return load(orderId, false);
    }

    @Transactional
    public Reservation commit(UUID orderId) {
        return finish(orderId, Status.COMMITTED);
    }

    @Transactional
    public Reservation release(UUID orderId) {
        return finish(orderId, Status.RELEASED);
    }

    private Reservation finish(UUID orderId, Status target) {
        Reservation current = load(orderId, true);
        if (current.status() == target) {
            return current;
        }
        if (current.status() != Status.RESERVED) {
            throw new ReservationConflictException(
                    "Cannot change a reservation from " + current.status() + " to " + target + ".");
        }
        if (target == Status.RELEASED) {
            // The reservation lock prevents a second release from restoring stock again.
            int updated = jdbc.sql("""
                    UPDATE product_stock SET available_quantity = available_quantity + :quantity
                    WHERE product_id = :productId
                    """)
                    .param("productId", current.productId().toString())
                    .param("quantity", current.quantity())
                    .update();
            if (updated != 1) {
                throw new IllegalStateException("Stock row for reserved product is missing.");
            }
        }
        return setStatus(current, target);
    }

    private Reservation load(UUID orderId, boolean lock) {
        String sql = """
                SELECT product_id, quantity, status
                FROM inventory_reservation WHERE order_id = :orderId
                """;
        return jdbc.sql(lock ? sql + " FOR UPDATE" : sql)
                .param("orderId", orderId.toString())
                .query((rs, rowNum) -> new Reservation(orderId, UUID.fromString(rs.getString("product_id")),
                        rs.getInt("quantity"), Status.valueOf(rs.getString("status"))))
                .optional()
                .orElseThrow(ReservationNotFoundException::new);
    }

    private Reservation setStatus(Reservation current, Status status) {
        jdbc.sql("UPDATE inventory_reservation SET status = :status WHERE order_id = :orderId")
                .param("status", status.name())
                .param("orderId", current.orderId().toString())
                .update();
        return new Reservation(current.orderId(), current.productId(), current.quantity(), status);
    }

    public record Reservation(UUID orderId, UUID productId, int quantity, Status status) {}

    public enum Status { PENDING, RESERVED, REJECTED, COMMITTED, RELEASED }

    static class ReservationConflictException extends RuntimeException {
        ReservationConflictException(String message) {
            super(message);
        }
    }

    static class ReservationNotFoundException extends RuntimeException {}
}
