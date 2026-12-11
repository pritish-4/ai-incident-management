package com.incidentlab.payments;

import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PaymentService {
    private final JdbcClient jdbc;

    public PaymentService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    @Transactional
    public Authorization authorize(UUID attemptId, long amountMinor, String currency, Scenario scenario) {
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

        Payment current = load(attemptId, true);
        if (current.amountMinor() != amountMinor || !current.currency().equals(currency)
                || current.scenario() != scenario) {
            throw new Conflict("This payment attempt already exists with different details.");
        }
        if (current.status() != Status.PENDING) {
            return new Authorization(current, false);
        }

        Status outcome = scenario == Scenario.DECLINE ? Status.DECLINED : Status.AUTHORIZED;
        return new Authorization(setStatus(current, outcome), scenario == Scenario.TIMEOUT_AFTER_APPROVAL);
    }

    public Payment get(UUID attemptId) {
        return load(attemptId, false);
    }

    @Transactional
    public Payment voidAuthorization(UUID attemptId) {
        Payment current = load(attemptId, true);
        return switch (current.status()) {
            case AUTHORIZED -> setStatus(current, Status.VOIDED);
            case VOIDED -> current;
            case PENDING, DECLINED -> throw new Conflict("Only an authorized payment can be voided.");
        };
    }

    private Payment load(UUID attemptId, boolean lock) {
        String sql = """
                SELECT amount_minor, currency, scenario, status
                FROM payment_attempt WHERE attempt_id = :attemptId
                """;
        return jdbc.sql(lock ? sql + " FOR UPDATE" : sql)
                .param("attemptId", attemptId.toString())
                .query((rs, rowNum) -> new Payment(attemptId, rs.getLong("amount_minor"), rs.getString("currency"),
                        Scenario.valueOf(rs.getString("scenario")), Status.valueOf(rs.getString("status"))))
                .optional()
                .orElseThrow(NotFound::new);
    }

    private Payment setStatus(Payment payment, Status status) {
        jdbc.sql("UPDATE payment_attempt SET status = :status WHERE attempt_id = :attemptId")
                .param("status", status.name())
                .param("attemptId", payment.attemptId().toString())
                .update();
        return new Payment(payment.attemptId(), payment.amountMinor(), payment.currency(), payment.scenario(), status);
    }

    public record Payment(UUID attemptId, long amountMinor, String currency, Scenario scenario, Status status) {}

    public record Authorization(Payment payment, boolean simulateTimeout) {}

    public enum Scenario { APPROVE, DECLINE, TIMEOUT_AFTER_APPROVAL }

    public enum Status { PENDING, AUTHORIZED, DECLINED, VOIDED }

    static class Conflict extends RuntimeException {
        Conflict(String message) {
            super(message);
        }
    }

    static class NotFound extends RuntimeException {}
}
