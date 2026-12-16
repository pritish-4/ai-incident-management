package com.incidentlab.orders;

import java.time.Instant;
import java.util.UUID;

record CheckoutOrder(UUID id, Details details, Step step, Reason reason, long revision, Instant createdAt) {
    record Details(UUID productId, int quantity, long amountMinor, String currency, Scenario scenario) {}

    enum Scenario { APPROVE, DECLINE, TIMEOUT_AFTER_APPROVAL }

    enum Step {
        RESERVE, AUTHORIZE, COMMIT, RELEASE, VOID, CONFIRMED, CANCELLED, NEEDS_ATTENTION;

        boolean finished() {
            return this == CONFIRMED || this == CANCELLED || this == NEEDS_ATTENTION;
        }
    }

    enum Reason {
        INVENTORY_UNAVAILABLE, PAYMENT_DECLINED, PAYMENT_VOIDED, INVENTORY_COMMIT_FAILED, DEPENDENCY_CONFLICT
    }
}
