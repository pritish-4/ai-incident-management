package com.incidentlab.notifications;

import java.sql.Types;
import java.util.Optional;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

@Repository
class NotificationRepository {
    private final JdbcClient jdbc;
    private final TransactionTemplate transaction;

    NotificationRepository(JdbcClient jdbc, PlatformTransactionManager manager) {
        this.jdbc = jdbc;
        this.transaction = new TransactionTemplate(manager);
    }

    void enqueue(NotificationEvent event, String recipient) {
        jdbc.sql("""
                INSERT INTO notification (event_id, event_type, subject_ref, alert_start, occurred_at,
                                          recipient, next_attempt_at)
                VALUES (:id, :kind, :reference, :alertStart, :occurredAt, :recipient, UTC_TIMESTAMP(6))
                ON DUPLICATE KEY UPDATE event_id = event_id
                """).param("id", event.id()).param("kind", event.type().name())
                .param("reference", event.reference()).param("alertStart", event.alertStart(), Types.VARCHAR)
                .param("occurredAt", event.occurredAt()).param("recipient", recipient).update();
    }

    Optional<Delivery> claim() {
        return transaction.execute(status -> {
            var pending = jdbc.sql("""
                    SELECT event_id, event_type, subject_ref, alert_start, occurred_at, recipient, attempt_count
                    FROM notification WHERE delivered_at IS NULL AND next_attempt_at <= UTC_TIMESTAMP(6)
                    ORDER BY next_attempt_at, event_id LIMIT 1 FOR UPDATE SKIP LOCKED
                    """).query((row, rowNum) -> new Delivery(
                            new NotificationEvent(row.getString("event_id"),
                                    NotificationEvent.Type.valueOf(row.getString("event_type")),
                                    row.getString("subject_ref"), row.getString("alert_start"),
                                    row.getString("occurred_at")),
                            row.getString("recipient"), row.getLong("attempt_count") + 1)).optional();
            pending.ifPresent(this::recordClaim);
            return pending;
        });
    }

    private void recordClaim(Delivery delivery) {
        String id = delivery.event().id();
        if (delivery.attempt() > 1) {
            jdbc.sql("""
                    UPDATE notification_attempt SET status = 'UNKNOWN', finished_at = UTC_TIMESTAMP(6)
                    WHERE event_id = :id AND attempt_no = :previous AND status = 'SENDING'
                    """).param("id", id).param("previous", delivery.attempt() - 1).update();
        }
        jdbc.sql("""
                UPDATE notification SET attempt_count = :attempt,
                    next_attempt_at = UTC_TIMESTAMP(6) + INTERVAL 30 SECOND
                WHERE event_id = :id
                """).param("id", id).param("attempt", delivery.attempt()).update();
        jdbc.sql("""
                INSERT INTO notification_attempt (event_id, attempt_no, status, started_at)
                VALUES (:id, :attempt, 'SENDING', UTC_TIMESTAMP(6))
                """).param("id", id).param("attempt", delivery.attempt()).update();
    }

    void finish(Delivery delivery, Integer httpStatus) {
        boolean delivered = httpStatus != null && httpStatus >= 200 && httpStatus < 300;
        transaction.executeWithoutResult(status -> {
            String id = delivery.event().id();
            int updated = jdbc.sql("""
                    UPDATE notification SET delivered_at = IF(:delivered, UTC_TIMESTAMP(6), NULL),
                        next_attempt_at = UTC_TIMESTAMP(6) + INTERVAL 30 SECOND
                    WHERE event_id = :id AND attempt_count = :attempt AND delivered_at IS NULL
                    """).param("id", id).param("attempt", delivery.attempt()).param("delivered", delivered).update();
            if (updated == 1) {
                jdbc.sql("""
                        UPDATE notification_attempt SET status = :outcome, finished_at = UTC_TIMESTAMP(6),
                            http_status = :httpStatus
                        WHERE event_id = :id AND attempt_no = :attempt
                        """).param("id", id).param("attempt", delivery.attempt())
                        .param("outcome", delivered ? "DELIVERED" : "RETRY")
                        .param("httpStatus", httpStatus, Types.INTEGER).update();
            }
        });
    }

    record Delivery(NotificationEvent event, String recipient, long attempt) {}
}
