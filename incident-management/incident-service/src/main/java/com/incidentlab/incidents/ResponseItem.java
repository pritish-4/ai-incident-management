package com.incidentlab.incidents;

import java.util.UUID;

record ResponseItem(UUID itemId, Kind kind, String summary, Status status) {
    enum Kind { TASK, MITIGATION }

    enum Status {
        OPEN, IN_PROGRESS, COMPLETED;

        boolean canAdvanceTo(Status target) {
            return switch (this) {
                case OPEN -> target == IN_PROGRESS || target == COMPLETED;
                case IN_PROGRESS -> target == COMPLETED;
                case COMPLETED -> false;
            };
        }
    }
}
