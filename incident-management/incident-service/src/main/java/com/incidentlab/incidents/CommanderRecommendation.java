package com.incidentlab.incidents;

import com.incidentlab.incidents.Incident.Severity;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Optional;
import java.util.UUID;

record CommanderRecommendation(UUID incidentId, Evidence evidence, String reason, Instant recommendedAt,
                               Decision decision, Instant decidedAt) {
    enum Decision { APPROVED, DISMISSED }

    record Evidence(Severity severity, boolean impactRecorded, long openSeconds, long linkedAlertCount) {
        private static final long MIN_OPEN_SECONDS = Duration.ofMinutes(15).toSeconds();
        private static final long MIN_LINKED_ALERTS = 2;

        Optional<String> recommendationReason() {
            if (severity == Severity.CRITICAL) {
                return Optional.of("Severity is CRITICAL.");
            }
            if (severity != Severity.HIGH) {
                return Optional.empty();
            }
            var signals = new ArrayList<String>();
            if (impactRecorded) {
                signals.add("a recorded customer-impact summary");
            }
            if (openSeconds >= MIN_OPEN_SECONDS) {
                signals.add("at least 15 minutes open");
            }
            if (linkedAlertCount >= MIN_LINKED_ALERTS) {
                signals.add("at least two linked alert episodes");
            }
            return signals.isEmpty() ? Optional.empty()
                    : Optional.of("Severity is HIGH. Additional signals include " + String.join(", ", signals) + ".");
        }
    }
}
