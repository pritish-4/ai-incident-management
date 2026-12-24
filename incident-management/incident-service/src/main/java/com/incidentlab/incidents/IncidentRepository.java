package com.incidentlab.incidents;

import com.incidentlab.incidents.Incident.Creation;
import com.incidentlab.incidents.Incident.EventType;
import com.incidentlab.incidents.Incident.Severity;
import com.incidentlab.incidents.Incident.Status;
import com.incidentlab.incidents.Incident.TimelineEntry;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class IncidentRepository {
    private static final DateTimeFormatter START = new DateTimeFormatterBuilder().appendInstant(9).toFormatter();
    private static final String SELECT = """
            SELECT incident_id, title, severity, status, source_fingerprint, source_starts_at,
                   created_at, resolved_at, assigned_team, impact_summary
            FROM incident
            """;
    private static final String SELECT_RESPONSE_ITEM = """
            SELECT item_id, kind, summary, status FROM incident_response_item WHERE incident_id = :id
            """;
    private final JdbcClient jdbc;

    IncidentRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    void insert(UUID id, UUID requestKey, Creation input) {
        var query = jdbc.sql("""
                INSERT INTO incident (incident_id, request_key, title, severity, status, source_fingerprint,
                                      source_starts_at, created_at)
                VALUES (:id, :key, :title, :severity, 'OPEN', :fingerprint, :startsAt, UTC_TIMESTAMP(6))
                """).param("id", id.toString()).param("key", requestKey.toString())
                .param("title", input.title()).param("severity", input.severity().name());
        withAlert(query, input.alert()).update();
    }

    Optional<Incident> find(UUID id, boolean lock) {
        return jdbc.sql(SELECT + " WHERE incident_id = :id" + (lock ? " FOR UPDATE" : ""))
                .param("id", id.toString()).query(this::read).optional();
    }

    Optional<Incident> findByRequestKey(UUID key, boolean lock) {
        return jdbc.sql(SELECT + " WHERE request_key = :key" + (lock ? " FOR UPDATE" : ""))
                .param("key", key.toString()).query(this::read).optional();
    }

    List<Incident> recent(int limit) {
        return jdbc.sql(SELECT + " ORDER BY created_at DESC, incident_id DESC LIMIT :limit")
                .param("limit", limit).query(this::read).list();
    }

    Optional<UUID> linkOwner(AlertReference alert, boolean lock) {
        return withAlert(jdbc.sql("""
                SELECT incident_id FROM incident_alert WHERE fingerprint = :fingerprint AND starts_at = :startsAt
                """ + (lock ? " FOR UPDATE" : "")), alert)
                .query((row, rowNumber) -> UUID.fromString(row.getString("incident_id"))).optional();
    }

    void link(UUID id, AlertReference alert) {
        withAlert(jdbc.sql("""
                INSERT INTO incident_alert (incident_id, fingerprint, starts_at) VALUES (:id, :fingerprint, :startsAt)
                """).param("id", id.toString()), alert).update();
    }

    List<AlertReference> linkedAlerts(UUID id, int offset, int limit) {
        return jdbc.sql("""
                SELECT fingerprint, starts_at FROM incident_alert WHERE incident_id = :id
                ORDER BY fingerprint, starts_at LIMIT :limit OFFSET :offset
                """).param("id", id.toString()).param("limit", limit).param("offset", offset)
                .query((row, rowNumber) -> readAlert(row, "fingerprint", "starts_at")).list();
    }

    void assign(UUID id, String team) {
        jdbc.sql("UPDATE incident SET assigned_team = :team WHERE incident_id = :id")
                .param("id", id.toString()).param("team", team).update();
    }

    void updateImpact(UUID id, String summary) {
        jdbc.sql("UPDATE incident SET impact_summary = :summary WHERE incident_id = :id")
                .param("id", id.toString()).param("summary", summary).update();
    }

    Optional<ResponseItem> findResponseItem(UUID id, UUID itemId) {
        return jdbc.sql(SELECT_RESPONSE_ITEM + " AND item_id = :itemId")
                .param("id", id.toString()).param("itemId", itemId.toString())
                .query(this::readResponseItem).optional();
    }

    List<ResponseItem> responseItems(UUID id, int offset, int limit) {
        return jdbc.sql(SELECT_RESPONSE_ITEM + " ORDER BY created_at, item_id LIMIT :limit OFFSET :offset")
                .param("id", id.toString()).param("limit", limit).param("offset", offset)
                .query(this::readResponseItem).list();
    }

    void insertResponseItem(UUID id, ResponseItem item) {
        jdbc.sql("""
                INSERT INTO incident_response_item (incident_id, item_id, kind, summary, status, created_at)
                VALUES (:id, :itemId, :kind, :summary, :status, UTC_TIMESTAMP(6))
                """).param("id", id.toString()).param("itemId", item.itemId().toString())
                .param("kind", item.kind().name()).param("summary", item.summary())
                .param("status", item.status().name()).update();
    }

    void updateResponseStatus(UUID id, ResponseItem item) {
        jdbc.sql("""
                UPDATE incident_response_item SET status = :status WHERE incident_id = :id AND item_id = :itemId
                """).param("id", id.toString()).param("itemId", item.itemId().toString())
                .param("status", item.status().name()).update();
    }

    void recordResponseItem(UUID id, EventType type, ResponseItem item) {
        jdbc.sql("""
                INSERT INTO incident_event (incident_id, event_type, occurred_at, response_item_id,
                                            response_kind, response_summary, response_status)
                VALUES (:id, :type, UTC_TIMESTAMP(6), :itemId, :kind, :summary, :status)
                """).param("id", id.toString()).param("type", type.name())
                .param("itemId", item.itemId().toString()).param("kind", item.kind().name())
                .param("summary", item.summary()).param("status", item.status().name()).update();
    }

    CommanderRecommendation.Evidence commanderEvidence(Incident incident) {
        return jdbc.sql("""
                SELECT UTC_TIMESTAMP(6) AS evaluated_at, COUNT(*) AS linked_alert_count
                FROM incident_alert WHERE incident_id = :id
                """).param("id", incident.incidentId().toString())
                .query((row, rowNumber) -> new CommanderRecommendation.Evidence(incident.severity(),
                        incident.impactSummary() != null,
                        Math.max(0, Duration.between(incident.createdAt(), timestamp(row, "evaluated_at")).toSeconds()),
                        row.getLong("linked_alert_count"))).single();
    }

    Optional<CommanderRecommendation> findCommanderRecommendation(UUID id) {
        return jdbc.sql("""
                SELECT severity, impact_recorded, open_seconds, linked_alert_count, reason, recommended_at,
                       decision, decided_at
                FROM incident_commander_recommendation WHERE incident_id = :id
                """).param("id", id.toString())
                .query((row, rowNumber) -> {
                    var evidence = new CommanderRecommendation.Evidence(Severity.valueOf(row.getString("severity")),
                            row.getBoolean("impact_recorded"), row.getLong("open_seconds"),
                            row.getLong("linked_alert_count"));
                    String decision = row.getString("decision");
                    return new CommanderRecommendation(id, evidence, row.getString("reason"),
                            timestamp(row, "recommended_at"),
                            decision == null ? null : CommanderRecommendation.Decision.valueOf(decision),
                            timestamp(row, "decided_at"));
                }).optional();
    }

    void insertCommanderRecommendation(UUID id, CommanderRecommendation.Evidence evidence, String reason) {
        jdbc.sql("""
                INSERT INTO incident_commander_recommendation
                    (incident_id, severity, impact_recorded, open_seconds, linked_alert_count, reason, recommended_at)
                VALUES (:id, :severity, :impact, :openSeconds, :alertCount, :reason, UTC_TIMESTAMP(6))
                """).param("id", id.toString()).param("severity", evidence.severity().name())
                .param("impact", evidence.impactRecorded()).param("openSeconds", evidence.openSeconds())
                .param("alertCount", evidence.linkedAlertCount()).param("reason", reason).update();
    }

    void decideCommanderRecommendation(UUID id, CommanderRecommendation.Decision decision) {
        jdbc.sql("""
                UPDATE incident_commander_recommendation SET decision = :decision, decided_at = UTC_TIMESTAMP(6)
                WHERE incident_id = :id
                """).param("id", id.toString()).param("decision", decision.name()).update();
    }

    void enqueueCommanderNotification(UUID id) {
        jdbc.sql("""
                INSERT INTO incident_notification_outbox (incident_id, occurred_at)
                VALUES (:id, UTC_TIMESTAMP(6))
                """).param("id", id.toString()).update();
    }

    void resolve(UUID id) {
        jdbc.sql("""
                UPDATE incident SET status = 'RESOLVED', resolved_at = UTC_TIMESTAMP(6) WHERE incident_id = :id
                """).param("id", id.toString()).update();
    }

    void record(UUID id, EventType type, AlertReference alert) {
        record(id, type, alert, null, null);
    }

    void recordAssignment(UUID id, String team) {
        record(id, EventType.TEAM_ASSIGNED, null, team, null);
    }

    void recordImpact(UUID id, String summary) {
        record(id, EventType.IMPACT_UPDATED, null, null, summary);
    }

    private void record(UUID id, EventType type, AlertReference alert, String team, String summary) {
        withAlert(jdbc.sql("""
                INSERT INTO incident_event (incident_id, event_type, occurred_at, fingerprint, starts_at,
                                            assigned_team, impact_summary)
                VALUES (:id, :type, UTC_TIMESTAMP(6), :fingerprint, :startsAt, :team, :summary)
                """).param("id", id.toString()).param("type", type.name())
                .param("team", team, Types.VARCHAR).param("summary", summary, Types.VARCHAR), alert).update();
    }

    List<TimelineEntry> timeline(UUID id, long after, int limit) {
        return jdbc.sql("""
                SELECT event_id, event_type, occurred_at, fingerprint, starts_at, assigned_team, impact_summary,
                       response_item_id, response_kind, response_summary, response_status
                FROM incident_event WHERE incident_id = :id AND event_id > :after
                ORDER BY event_id LIMIT :limit
                """).param("id", id.toString()).param("after", after).param("limit", limit)
                .query((row, rowNumber) -> new TimelineEntry(row.getLong("event_id"),
                        EventType.valueOf(row.getString("event_type")), timestamp(row, "occurred_at"),
                        readAlert(row, "fingerprint", "starts_at"), row.getString("assigned_team"),
                        row.getString("impact_summary"), readResponseSnapshot(row))).list();
    }

    private ResponseItem readResponseItem(ResultSet row, int rowNumber) throws SQLException {
        return new ResponseItem(UUID.fromString(row.getString("item_id")), ResponseItem.Kind.valueOf(row.getString("kind")),
                row.getString("summary"), ResponseItem.Status.valueOf(row.getString("status")));
    }

    private ResponseItem readResponseSnapshot(ResultSet row) throws SQLException {
        String itemId = row.getString("response_item_id");
        if (itemId == null) {
            return null;
        }
        return new ResponseItem(UUID.fromString(itemId), ResponseItem.Kind.valueOf(row.getString("response_kind")),
                row.getString("response_summary"), ResponseItem.Status.valueOf(row.getString("response_status")));
    }

    private Incident read(ResultSet row, int rowNumber) throws SQLException {
        return new Incident(UUID.fromString(row.getString("incident_id")), row.getString("title"),
                Severity.valueOf(row.getString("severity")), Status.valueOf(row.getString("status")),
                readAlert(row, "source_fingerprint", "source_starts_at"),
                timestamp(row, "created_at"), timestamp(row, "resolved_at"),
                row.getString("assigned_team"), row.getString("impact_summary"));
    }

    private JdbcClient.StatementSpec withAlert(JdbcClient.StatementSpec query, AlertReference alert) {
        return query.param("fingerprint", alert == null ? null : alert.fingerprint(), Types.CHAR)
                .param("startsAt", alert == null ? null : START.format(alert.startsAt()), Types.CHAR);
    }

    private AlertReference readAlert(ResultSet row, String fingerprintColumn, String startColumn) throws SQLException {
        String fingerprint = row.getString(fingerprintColumn);
        return fingerprint == null ? null : new AlertReference(fingerprint, Instant.parse(row.getString(startColumn)));
    }

    private Instant timestamp(ResultSet row, String column) throws SQLException {
        LocalDateTime value = row.getObject(column, LocalDateTime.class);
        return value == null ? null : value.toInstant(ZoneOffset.UTC);
    }
}
