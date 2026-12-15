package com.incidentlab.alerts;

import com.incidentlab.alerts.AlertEpisode.Status;
import java.sql.Types;
import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.util.List;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

@Repository
class AlertRepository {
    private static final DateTimeFormatter TIMESTAMP = new DateTimeFormatterBuilder().appendInstant(9).toFormatter();
    private final JdbcClient jdbc;

    AlertRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    void save(AlertEpisode alert) {
        jdbc.sql("""
                INSERT INTO alert_episode (fingerprint, starts_at, alert_name, service, severity, status, resolved_at)
                VALUES (:fingerprint, :startsAt, :alertName, :service, :severity, :status, :resolvedAt)
                ON DUPLICATE KEY UPDATE
                    status = IF(status = 'RESOLVED', status, :status),
                    resolved_at = COALESCE(resolved_at, :resolvedAt)
                """)
                .param("fingerprint", alert.fingerprint())
                .param("startsAt", TIMESTAMP.format(alert.startsAt()))
                .param("alertName", alert.alertName())
                .param("service", alert.service(), Types.VARCHAR)
                .param("severity", alert.severity(), Types.VARCHAR)
                .param("status", alert.status().name())
                .param("resolvedAt", alert.resolvedAt() == null ? null : TIMESTAMP.format(alert.resolvedAt()), Types.CHAR)
                .update();
    }

    List<AlertEpisode> recent(Status status, int limit) {
        String filter = status == null ? "" : " WHERE status = :status";
        var query = jdbc.sql("""
                SELECT fingerprint, starts_at, alert_name, service, severity, status, resolved_at
                FROM alert_episode
                """ + filter + " ORDER BY received_at DESC, fingerprint DESC, starts_at DESC LIMIT :limit")
                .param("limit", limit);
        if (status != null) {
            query.param("status", status.name());
        }
        return query.query((row, rowNumber) -> {
            String resolvedAt = row.getString("resolved_at");
            return new AlertEpisode(row.getString("fingerprint"), Instant.parse(row.getString("starts_at")),
                    row.getString("alert_name"), row.getString("service"), row.getString("severity"),
                    Status.valueOf(row.getString("status")), resolvedAt == null ? null : Instant.parse(resolvedAt));
        }).list();
    }
}
