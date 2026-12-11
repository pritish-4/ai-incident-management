package com.incidentlab.payments;

import com.incidentlab.payments.PaymentAttempt.Scenario;
import com.incidentlab.payments.PaymentAttempt.Status;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class PaymentAttemptRepository {
    private final JdbcClient jdbc;

    PaymentAttemptRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    void insertPendingIfAbsent(UUID attemptId, long amountMinor, String currency, Scenario scenario) {
        // The primary key serializes requests for the same payment attempt.
        jdbc.sql("""
                INSERT INTO payment_attempt (attempt_id, amount_minor, currency, scenario, status)
                VALUES (:attemptId, :amountMinor, :currency, :scenario, 'PENDING')
                ON DUPLICATE KEY UPDATE attempt_id = attempt_id
                """)
                .param("attemptId", attemptId.toString())
                .param("amountMinor", amountMinor)
                .param("currency", currency)
                .param("scenario", scenario.name())
                .update();
    }

    Optional<PaymentAttempt> find(UUID attemptId) {
        return find(attemptId, false);
    }

    Optional<PaymentAttempt> findForUpdate(UUID attemptId) {
        return find(attemptId, true);
    }

    void updateStatus(UUID attemptId, Status status) {
        jdbc.sql("UPDATE payment_attempt SET status = :status WHERE attempt_id = :attemptId")
                .param("status", status.name())
                .param("attemptId", attemptId.toString())
                .update();
    }

    private Optional<PaymentAttempt> find(UUID attemptId, boolean lock) {
        String sql = """
                SELECT amount_minor, currency, scenario, status
                FROM payment_attempt WHERE attempt_id = :attemptId
                """;
        return jdbc.sql(lock ? sql + " FOR UPDATE" : sql)
                .param("attemptId", attemptId.toString())
                .query((rs, rowNum) -> new PaymentAttempt(attemptId, rs.getLong("amount_minor"), rs.getString("currency"),
                        Scenario.valueOf(rs.getString("scenario")), Status.valueOf(rs.getString("status"))))
                .optional();
    }
}
