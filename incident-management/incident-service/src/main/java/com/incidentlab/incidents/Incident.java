package com.incidentlab.incidents;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

record Incident(UUID incidentId, String title, Severity severity, Status status, AlertReference sourceAlert,
                Instant createdAt, Instant resolvedAt, String assignedTeam, String impactSummary) {
    enum Severity { LOW, MEDIUM, HIGH, CRITICAL }

    enum Status { OPEN, RESOLVED }

    record Creation(String title, Severity severity, AlertReference alert) {
        boolean matches(Incident incident) {
            return title.equals(incident.title()) && severity == incident.severity()
                    && Objects.equals(alert, incident.sourceAlert());
        }
    }

    record TimelineEntry(long eventId, EventType type, Instant occurredAt, AlertReference alert,
                         String assignedTeam, String impactSummary) {}

    enum EventType { CREATED, ALERT_LINKED, RESOLVED, TEAM_ASSIGNED, IMPACT_UPDATED }
}
