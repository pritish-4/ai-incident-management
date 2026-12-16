package com.incidentlab.orders;

import com.incidentlab.orders.CheckoutOrder.Details;
import com.incidentlab.orders.CheckoutOrder.Reason;
import com.incidentlab.orders.CheckoutOrder.Scenario;
import com.incidentlab.orders.CheckoutOrder.Step;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class OrderRepository {
    private static final String SELECT = """
            SELECT order_id, product_id, quantity, amount_minor, currency, scenario, step, reason, revision, created_at
            FROM checkout_order
            """;

    private final JdbcClient jdbc;

    OrderRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    void insertIfAbsent(UUID orderId, UUID requestKey, Details details) {
        jdbc.sql("""
                INSERT INTO checkout_order
                    (order_id, request_key, product_id, quantity, amount_minor, currency, scenario, step,
                     next_action_at, created_at)
                VALUES (:id, :requestKey, :product, :quantity, :amount, :currency, :scenario, 'RESERVE',
                        UTC_TIMESTAMP(6), UTC_TIMESTAMP(6))
                ON DUPLICATE KEY UPDATE order_id = order_id
                """)
                .param("id", orderId.toString())
                .param("requestKey", requestKey.toString())
                .param("product", details.productId().toString())
                .param("quantity", details.quantity())
                .param("amount", details.amountMinor())
                .param("currency", details.currency())
                .param("scenario", details.scenario().name())
                .update();
    }

    Optional<CheckoutOrder> findByRequestKey(UUID requestKey) {
        return jdbc.sql(SELECT + " WHERE request_key = :key FOR UPDATE")
                .param("key", requestKey.toString())
                .query(this::read).optional();
    }

    Optional<CheckoutOrder> find(UUID orderId) {
        return jdbc.sql(SELECT + " WHERE order_id = :id")
                .param("id", orderId.toString())
                .query(this::read).optional();
    }

    List<CheckoutOrder> due() {
        return jdbc.sql(SELECT + """
                WHERE next_action_at <= UTC_TIMESTAMP(6)
                ORDER BY next_action_at, order_id
                LIMIT 8
                """).query(this::read).list();
    }

    boolean claim(CheckoutOrder order) {
        return jdbc.sql("""
                UPDATE checkout_order
                SET next_action_at = DATE_ADD(UTC_TIMESTAMP(6), INTERVAL 10 SECOND), revision = revision + 1
                WHERE order_id = :id AND revision = :revision AND next_action_at <= UTC_TIMESTAMP(6)
                """)
                .param("id", order.id().toString())
                .param("revision", order.revision())
                .update() == 1;
    }

    boolean completeClaim(CheckoutOrder order, Step next, Reason reason, boolean retry) {
        return jdbc.sql("""
                UPDATE checkout_order
                SET step = :step, reason = :reason, revision = revision + 1,
                    next_action_at = CASE
                        WHEN :finished THEN NULL
                        WHEN :retry THEN DATE_ADD(UTC_TIMESTAMP(6), INTERVAL 1 SECOND)
                        ELSE UTC_TIMESTAMP(6)
                    END
                WHERE order_id = :id AND revision = :claimedRevision
                """)
                .param("step", next.name())
                .param("reason", reason == null ? null : reason.name(), Types.VARCHAR)
                .param("finished", next.finished())
                .param("retry", retry)
                .param("id", order.id().toString())
                .param("claimedRevision", order.revision() + 1)
                .update() == 1;
    }

    PendingOrders pendingOrders() {
        return jdbc.sql("""
                SELECT COUNT(*) AS pending_count, COALESCE(
                    GREATEST(0, TIMESTAMPDIFF(MICROSECOND, MIN(created_at), UTC_TIMESTAMP(6))) / 1000000, 0
                ) AS oldest_seconds
                FROM checkout_order
                WHERE next_action_at IS NOT NULL
                """).query((row, rowNumber) ->
                        new PendingOrders(row.getLong("pending_count"), row.getDouble("oldest_seconds"))).single();
    }

    record PendingOrders(long count, double oldestSeconds) {}

    private CheckoutOrder read(ResultSet row, int rowNumber) throws SQLException {
        var details = new Details(UUID.fromString(row.getString("product_id")), row.getInt("quantity"),
                row.getLong("amount_minor"), row.getString("currency"), Scenario.valueOf(row.getString("scenario")));
        String reason = row.getString("reason");
        LocalDateTime createdAt = row.getObject("created_at", LocalDateTime.class);
        return new CheckoutOrder(UUID.fromString(row.getString("order_id")), details,
                Step.valueOf(row.getString("step")), reason == null ? null : Reason.valueOf(reason),
                row.getLong("revision"), createdAt == null ? null : createdAt.toInstant(ZoneOffset.UTC));
    }
}
