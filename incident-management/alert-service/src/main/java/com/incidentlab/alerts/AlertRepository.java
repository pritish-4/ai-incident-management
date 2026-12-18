package com.incidentlab.alerts;

import com.incidentlab.alerts.AlertEpisode.Status;
import com.incidentlab.alerts.AlertTriage.DismissalReason;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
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
class AlertRepository {
    private static final DateTimeFormatter TIMESTAMP = new DateTimeFormatterBuilder().appendInstant(9).toFormatter();
    private static final String SELECT_EPISODE = """
            SELECT a.fingerprint, a.starts_at, a.alert_name, a.service, a.severity, a.status, a.resolved_at,
                   t.acknowledged_at, t.dismissed_at, t.dismissal_reason
            FROM alert_episode a
            LEFT JOIN alert_triage t ON t.fingerprint = a.fingerprint AND t.starts_at = a.starts_at
            """;
    private final JdbcClient jdbc;

    AlertRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    void save(AlertEpisode alert) {
        String startsAt = TIMESTAMP.format(alert.startsAt());
        String deliveryId = UUID.randomUUID().toString();
        jdbc.sql("""
                INSERT INTO alert_episode (fingerprint, starts_at, alert_name, service, severity, status,
                                           resolved_at, first_delivery_id)
                VALUES (:fingerprint, :startsAt, :alertName, :service, :severity, :status, :resolvedAt, :deliveryId)
                ON DUPLICATE KEY UPDATE
                    status = IF(status = 'RESOLVED', status, :status),
                    resolved_at = COALESCE(resolved_at, :resolvedAt)
                """)
                .param("fingerprint", alert.fingerprint()).param("startsAt", startsAt)
                .param("alertName", alert.alertName()).param("service", alert.service(), Types.VARCHAR)
                .param("severity", alert.severity(), Types.VARCHAR).param("status", alert.status().name())
                .param("resolvedAt", alert.resolvedAt() == null ? null : TIMESTAMP.format(alert.resolvedAt()), Types.CHAR)
                .param("deliveryId", deliveryId).update();
        if (alert.status() == Status.FIRING) {
            // The upsert preserves the original delivery ID on duplicates, including concurrent retries.
            jdbc.sql("""
                    INSERT INTO alert_notification_outbox (fingerprint, starts_at, occurred_at)
                    SELECT fingerprint, starts_at, UTC_TIMESTAMP(6)
                    FROM alert_episode
                    WHERE fingerprint = :fingerprint AND starts_at = :startsAt AND first_delivery_id = :deliveryId
                    """).param("fingerprint", alert.fingerprint()).param("startsAt", startsAt)
                    .param("deliveryId", deliveryId).update();
        }
    }

    List<AlertEpisode> recent(Status status, AlertTriage.Status triageStatus, int limit) {
        String sourceFilter = status == null ? "" : " AND a.status = :status";
        String triageFilter = triageStatus == null ? "" : switch (triageStatus) {
            case NEW -> " AND t.acknowledged_at IS NULL";
            case ACKNOWLEDGED -> " AND t.acknowledged_at IS NOT NULL AND t.dismissed_at IS NULL";
            case DISMISSED -> " AND t.dismissed_at IS NOT NULL";
        };
        var query = jdbc.sql(SELECT_EPISODE + " WHERE 1=1" + sourceFilter + triageFilter
                        + " ORDER BY a.received_at DESC, a.fingerprint DESC, a.starts_at DESC LIMIT :limit")
                .param("limit", limit);
        if (status != null) {
            query.param("status", status.name());
        }
        return query.query(this::read).list();
    }

    Optional<AlertEpisode> find(String fingerprint, Instant start) {
        return jdbc.sql(SELECT_EPISODE + " WHERE a.fingerprint = :fingerprint AND a.starts_at = :startsAt")
                .param("fingerprint", fingerprint)
                .param("startsAt", TIMESTAMP.format(start))
                .query(this::read).optional();
    }

    boolean lockEpisode(String fingerprint, Instant start) {
        return jdbc.sql("""
                SELECT fingerprint FROM alert_episode
                WHERE fingerprint = :fingerprint AND starts_at = :startsAt FOR UPDATE
                """)
                .param("fingerprint", fingerprint)
                .param("startsAt", TIMESTAMP.format(start))
                .query(String.class).optional().isPresent();
    }

    void acknowledge(String fingerprint, Instant start) {
        jdbc.sql("""
                INSERT INTO alert_triage (fingerprint, starts_at, acknowledged_at)
                VALUES (:fingerprint, :startsAt, UTC_TIMESTAMP(6))
                """)
                .param("fingerprint", fingerprint)
                .param("startsAt", TIMESTAMP.format(start))
                .update();
    }

    void dismiss(String fingerprint, Instant start, DismissalReason reason) {
        jdbc.sql("""
                UPDATE alert_triage
                SET dismissed_at = UTC_TIMESTAMP(6), dismissal_reason = :reason
                WHERE fingerprint = :fingerprint AND starts_at = :startsAt
                """)
                .param("fingerprint", fingerprint)
                .param("startsAt", TIMESTAMP.format(start))
                .param("reason", reason.name())
                .update();
    }

    private AlertEpisode read(ResultSet row, int rowNumber) throws SQLException {
        String resolvedAt = row.getString("resolved_at");
        return new AlertEpisode(row.getString("fingerprint"), Instant.parse(row.getString("starts_at")),
                row.getString("alert_name"), row.getString("service"), row.getString("severity"),
                Status.valueOf(row.getString("status")), resolvedAt == null ? null : Instant.parse(resolvedAt),
                readTriage(row));
    }

    private AlertTriage readTriage(ResultSet row) throws SQLException {
        LocalDateTime acknowledged = row.getObject("acknowledged_at", LocalDateTime.class);
        if (acknowledged == null) {
            return AlertTriage.NEW;
        }
        Instant acknowledgedAt = acknowledged.toInstant(ZoneOffset.UTC);
        LocalDateTime dismissed = row.getObject("dismissed_at", LocalDateTime.class);
        if (dismissed == null) {
            return new AlertTriage(AlertTriage.Status.ACKNOWLEDGED, acknowledgedAt, null, null);
        }
        return new AlertTriage(AlertTriage.Status.DISMISSED, acknowledgedAt, dismissed.toInstant(ZoneOffset.UTC),
                DismissalReason.valueOf(row.getString("dismissal_reason")));
    }
}
