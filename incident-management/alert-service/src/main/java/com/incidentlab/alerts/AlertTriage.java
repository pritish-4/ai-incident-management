package com.incidentlab.alerts;

import java.time.Instant;

record AlertTriage(Status status, Instant acknowledgedAt, Instant dismissedAt, DismissalReason dismissalReason) {
    static final AlertTriage NEW = new AlertTriage(Status.NEW, null, null, null);

    enum Status { NEW, ACKNOWLEDGED, DISMISSED }

    enum DismissalReason { DUPLICATE, EXPECTED, NO_ACTION_NEEDED }
}
