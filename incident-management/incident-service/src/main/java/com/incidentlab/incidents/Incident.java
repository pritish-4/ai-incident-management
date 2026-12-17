package com.incidentlab.incidents;

import com.fasterxml.jackson.annotation.JsonInclude;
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
                         String assignedTeam, String impactSummary,
                         @JsonInclude(JsonInclude.Include.NON_NULL) ResponseItem responseItem) {}

    enum EventType { CREATED, ALERT_LINKED, RESOLVED, TEAM_ASSIGNED, IMPACT_UPDATED,
        RESPONSE_ITEM_ADDED, RESPONSE_ITEM_STATUS_CHANGED, COMMANDER_RECOMMENDED,
        COMMANDER_RECOMMENDATION_APPROVED, COMMANDER_RECOMMENDATION_DISMISSED }
}
