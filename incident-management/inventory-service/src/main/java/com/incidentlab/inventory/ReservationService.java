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

        Reservation current = jdbc.sql("""
                SELECT product_id, quantity, status
                FROM inventory_reservation WHERE order_id = :orderId FOR UPDATE
                """)
                .param("orderId", orderId.toString())
                .query((rs, rowNum) -> new Reservation(orderId, UUID.fromString(rs.getString("product_id")),
                        rs.getInt("quantity"), Status.valueOf(rs.getString("status"))))
                .single();

        if (!current.productId().equals(productId) || current.quantity() != quantity) {
            throw new ReservationConflictException();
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

        Status status = updated == 1 ? Status.RESERVED : Status.REJECTED;
        jdbc.sql("UPDATE inventory_reservation SET status = :status WHERE order_id = :orderId")
                .param("status", status.name())
                .param("orderId", orderId.toString())
                .update();
        return new Reservation(orderId, productId, quantity, status);
    }

    public record Reservation(UUID orderId, UUID productId, int quantity, Status status) {}

    public enum Status { PENDING, RESERVED, REJECTED }

    static class ReservationConflictException extends RuntimeException {}
}
