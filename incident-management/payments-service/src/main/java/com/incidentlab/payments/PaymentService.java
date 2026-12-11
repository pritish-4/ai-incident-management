package com.incidentlab.payments;

import com.incidentlab.payments.PaymentAttempt.Scenario;
import com.incidentlab.payments.PaymentAttempt.Status;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class PaymentService {
    private final PaymentAttemptRepository repository;

    public PaymentService(PaymentAttemptRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public Authorization authorize(UUID attemptId, long amountMinor, String currency, Scenario scenario) {
        repository.insertPendingIfAbsent(attemptId, amountMinor, currency, scenario);

        PaymentAttempt current = repository.findForUpdate(attemptId).orElseThrow(NotFound::new);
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

    public PaymentAttempt get(UUID attemptId) {
        return repository.find(attemptId).orElseThrow(NotFound::new);
    }

    @Transactional
    public PaymentAttempt voidAuthorization(UUID attemptId) {
        PaymentAttempt current = repository.findForUpdate(attemptId).orElseThrow(NotFound::new);
        return switch (current.status()) {
            case AUTHORIZED -> setStatus(current, Status.VOIDED);
            case VOIDED -> current;
            case PENDING, DECLINED -> throw new Conflict("Only an authorized payment can be voided.");
        };
    }

    private PaymentAttempt setStatus(PaymentAttempt payment, Status status) {
        repository.updateStatus(payment.attemptId(), status);
        return new PaymentAttempt(payment.attemptId(), payment.amountMinor(), payment.currency(), payment.scenario(), status);
    }

    public record Authorization(PaymentAttempt payment, boolean simulateTimeout) {}

    static class Conflict extends RuntimeException {
        Conflict(String message) {
            super(message);
        }
    }

    static class NotFound extends RuntimeException {}
}
