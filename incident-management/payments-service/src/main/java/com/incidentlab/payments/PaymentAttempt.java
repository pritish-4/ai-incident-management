package com.incidentlab.payments;

import java.util.UUID;

public record PaymentAttempt(UUID attemptId, long amountMinor, String currency, Scenario scenario, Status status) {
    public enum Scenario { APPROVE, DECLINE, TIMEOUT_AFTER_APPROVAL }

    public enum Status { PENDING, AUTHORIZED, DECLINED, VOIDED }
}
