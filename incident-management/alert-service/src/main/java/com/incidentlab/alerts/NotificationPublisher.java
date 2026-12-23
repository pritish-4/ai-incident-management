package com.incidentlab.alerts;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.scheduling.annotation.EnableScheduling;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
@EnableScheduling
@ConditionalOnProperty(name = "notifications.publisher.enabled", havingValue = "true")
class NotificationPublisher {
    private static final Logger LOG = LoggerFactory.getLogger(NotificationPublisher.class);
    private final JdbcClient jdbc;
    private final KafkaTemplate<String, String> kafka;
    private final ObjectMapper json;
    private final String topic;

    NotificationPublisher(JdbcClient jdbc, KafkaTemplate<String, String> kafka, ObjectMapper json,
                          @Value("${notifications.publisher.topic}") String topic) {
        this.jdbc = jdbc;
        this.kafka = kafka;
        this.json = json;
        this.topic = topic;
    }

    @Scheduled(fixedDelay = 1000)
    void publishPending() {
        var pending = jdbc.sql("""
                SELECT event_id, occurred_at, fingerprint, starts_at
                FROM alert_notification_outbox
                WHERE published_at IS NULL AND (retry_at IS NULL OR retry_at <= UTC_TIMESTAMP(6))
                ORDER BY event_id LIMIT 20
                """).query((row, rowNumber) -> new Event(row.getLong("event_id"),
                        row.getObject("occurred_at", LocalDateTime.class).toInstant(ZoneOffset.UTC),
                        row.getString("fingerprint"),
                        Instant.parse(row.getString("starts_at")))).list();
        for (Event event : pending) {
            if (!publish(event)) {
                return;
            }
        }
    }

    private boolean publish(Event event) {
        String key = "alert-service:" + event.id();
        try {
            String value = json.writeValueAsString(Map.of(
                    "eventId", key, "eventType", "ALERT_FIRING",
                    "occurredAt", event.occurredAt().toString(),
                    "fingerprint", event.fingerprint(), "startsAt", event.startsAt().toString()));
            kafka.send(topic, key, value).get(12, TimeUnit.SECONDS);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return false;
        } catch (JsonProcessingException | ExecutionException | TimeoutException |
                 org.apache.kafka.common.KafkaException | org.springframework.kafka.KafkaException failure) {
            LOG.warn("Notification event {} could not be published and will be retried ({})",
                    key, failure.getClass().getSimpleName());
            jdbc.sql("""
                    UPDATE alert_notification_outbox SET retry_at = UTC_TIMESTAMP(6) + INTERVAL 30 SECOND
                    WHERE event_id = :id AND published_at IS NULL
                    """).param("id", event.id()).update();
            return false;
        }

        jdbc.sql("""
                UPDATE alert_notification_outbox SET published_at = UTC_TIMESTAMP(6), retry_at = NULL
                WHERE event_id = :id AND published_at IS NULL
                """).param("id", event.id()).update();
        return true;
    }

    private record Event(long id, Instant occurredAt, String fingerprint, Instant startsAt) {}
}
