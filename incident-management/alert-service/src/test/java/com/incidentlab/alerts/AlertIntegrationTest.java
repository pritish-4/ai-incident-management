package com.incidentlab.alerts;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.ByteArrayInputStream;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.common.serialization.StringDeserializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.DefaultKafkaConsumerFactory;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@EnabledIfEnvironmentVariable(named = "ALERTS_TEST_DB_URL", matches = ".+")
@EnabledIfEnvironmentVariable(named = "INCIDENT_TEST_ACCESS_TOKEN", matches = ".+")
@EmbeddedKafka(kraft = true, partitions = 1, topics = "incident-notifications.v1")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AlertIntegrationTest {
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final String START = "2026-12-15T00:00:00.123456781Z";
    private static final String END = "2026-12-15T00:01:00Z";

    private final String fingerprint = UUID.randomUUID().toString().replace("-", "").substring(0, 16);

    @LocalServerPort int port;
    @Autowired JdbcClient jdbc;
    @Autowired ObjectMapper json;
    @Autowired KafkaTemplate<String, String> kafka;
    @Autowired EmbeddedKafkaBroker broker;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> System.getenv("ALERTS_TEST_DB_URL"));
    }

    @AfterAll
    static void closeClient() {
        HTTP.close();
    }

    @AfterEach
    void cleanUp() {
        jdbc.sql("DELETE FROM alert_episode WHERE fingerprint = ?").param(fingerprint).update();
    }

    @Test
    void concurrentFiringRetriesStoreOneEpisodeAndDiscardUnneededFields() throws Exception {
        String body = envelope(notification("firing", START, END));
        var first = HTTP.sendAsync(post(body), HttpResponse.BodyHandlers.ofString());
        var second = HTTP.sendAsync(post(body), HttpResponse.BodyHandlers.ofString());
        assertThat(first.get(10, TimeUnit.SECONDS).statusCode()).isEqualTo(204);
        assertThat(second.get(10, TimeUnit.SECONDS).statusCode()).isEqualTo(204);
        assertThat(count()).isEqualTo(1);
        assertThat(notificationCount()).isEqualTo(1);
        var alerts = list("?status=FIRING&limit=100");
        assertThat(alerts.toString()).doesNotContain("ignored-annotation", "generatorURL");
        var alert = matching(alerts);
        assertThat(alert.path("alertName").asText()).isEqualTo("OrdersCheckoutStalled");
        assertThat(alert.path("startsAt").asText()).isEqualTo(START);
        assertThat(alert.path("resolvedAt").isNull()).isTrue();
    }

    @Test
    void resolutionIsIdempotentAndLaterEpisodeOfSameFingerprintIsIndependent() throws Exception {
        assertThat(send(post(envelope(notification("firing", START, END)))).statusCode()).isEqualTo(204);
        String resolution = envelope(notification("resolved", START, END));
        assertThat(send(post(resolution)).statusCode()).isEqualTo(204);
        assertThat(send(post(resolution)).statusCode()).isEqualTo(204);
        assertThat(send(post(envelope(notification("firing", START, END)))).statusCode()).isEqualTo(204);
        assertThat(count()).isEqualTo(1);
        var resolved = matching(list("?status=RESOLVED&limit=100"));
        assertThat(resolved.path("resolvedAt").asText()).isEqualTo(END);
        assertThat(resolved.path("status").asText()).isEqualTo("RESOLVED");
        assertThat(send(post(envelope(notification("firing", "2026-12-15T00:02:00Z",
                "2026-12-15T00:03:00Z")))).statusCode()).isEqualTo(204);
        assertThat(count()).isEqualTo(2);
        assertThat(notificationCount()).isEqualTo(2);
        assertThat(matching(list("?status=FIRING&limit=100")).path("startsAt").asText())
                .isEqualTo("2026-12-15T00:02:00Z");
    }

    @Test
    void resolvedFirstAndLegacyEpisodesDoNotQueueNotifications() throws Exception {
        assertThat(send(post(envelope(notification("resolved", START, END)))).statusCode()).isEqualTo(204);
        assertThat(send(post(envelope(notification("firing", START, END)))).statusCode()).isEqualTo(204);

        String legacyStart = "2026-12-15T00:02:00Z";
        jdbc.sql("""
                INSERT INTO alert_episode (fingerprint, starts_at, alert_name, status)
                VALUES (?, '2026-12-15T00:02:00.000000000Z', 'LegacyAlert', 'FIRING')
                """).param(fingerprint).update();
        assertThat(send(post(envelope(notification("firing", legacyStart, END)))).statusCode()).isEqualTo(204);
        assertThat(count()).isEqualTo(2);
        assertThat(notificationCount()).isZero();
    }

    @Test
    void invalidAlertRejectsTheWholeBatch() throws Exception {
        String valid = notification("firing", START, END);
        for (String invalid : new String[]{
                notification("resolved", START, "2026-12-14T00:00:00Z"),
                notification("firing", "invalid-timestamp", END),
                notification("firing", "+999999999-12-31T23:59:59-01:00", END),
                notification("invalid-status", START, END)
        }) {
            var response = send(post(envelope(valid + "," + invalid)));
            assertThat(response.statusCode()).isEqualTo(400);
            assertThat(response.body()).doesNotContain("invalid-status", "invalid-timestamp");
            assertThat(count()).isZero();
        }
        assertThat(send(post(envelope(valid) + "{}")).statusCode()).isEqualTo(400);
        assertThat(send(post(envelope(valid).replace("\"truncatedAlerts\":0", "\"truncatedAlerts\":1")))
                .statusCode()).isEqualTo(400);
        assertThat(count()).isZero();
    }

    @Test
    void boundsChunkedBodiesAndInboxQueries() throws Exception {
        byte[] body = ("{\"padding\":\"" + "x".repeat(256 * 1024) + "\"}").getBytes(StandardCharsets.UTF_8);
        var chunked = request("/webhooks/alertmanager").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofInputStream(() -> new ByteArrayInputStream(body))).build();
        assertThat(send(chunked).statusCode()).isEqualTo(413);
        assertThat(send(request("/alerts?limit=101").GET().build()).statusCode()).isEqualTo(400);
        assertThat(send(request("/alerts?status=unknown").GET().build()).statusCode()).isEqualTo(400);
        assertThat(count()).isZero();
    }

    @Test
    void triageSurvivesSourceResolutionAndDoesNotCarryToAnotherEpisode() throws Exception {
        assertThat(send(post(envelope(notification("firing", START, END)))).statusCode()).isEqualTo(204);
        assertThat(detail(START).path("triage").path("status").asText()).isEqualTo("NEW");

        var premature = send(triage("dismissal", START, "&reason=EXPECTED"));
        assertThat(premature.statusCode()).isEqualTo(409);
        var ack = send(triage("acknowledgement", START, ""));
        assertThat(ack.statusCode()).isEqualTo(200);
        var acknowledgedAt = json.readTree(ack.body()).path("triage").path("acknowledgedAt").asText();
        assertThat(acknowledgedAt).isNotBlank();
        var ackRetry = send(triage("acknowledgement", START, ""));
        assertThat(ackRetry.body()).isEqualTo(ack.body());

        assertThat(send(post(envelope(notification("resolved", START, END)))).statusCode()).isEqualTo(204);
        var resolved = matching(list("?status=RESOLVED&triageStatus=ACKNOWLEDGED"));
        assertThat(resolved.path("triage").path("acknowledgedAt").asText()).isEqualTo(acknowledgedAt);

        var dismissal = send(triage("dismissal", START, "&reason=EXPECTED"));
        assertThat(dismissal.statusCode()).isEqualTo(200);
        var dismissed = json.readTree(dismissal.body());
        assertThat(dismissed.path("status").asText()).isEqualTo("RESOLVED");
        assertThat(dismissed.path("triage").path("dismissalReason").asText()).isEqualTo("EXPECTED");
        assertThat(dismissed.path("triage").path("dismissedAt").asText()).isNotBlank();
        assertThat(send(triage("dismissal", START, "&reason=EXPECTED")).body()).isEqualTo(dismissal.body());
        assertThat(send(triage("acknowledgement", START, "")).body()).isEqualTo(dismissal.body());
        assertThat(send(triage("dismissal", START, "&reason=DUPLICATE")).statusCode()).isEqualTo(409);

        String recurrence = "2026-12-15T00:02:00Z";
        assertThat(send(post(envelope(notification("firing", recurrence, END)))).statusCode()).isEqualTo(204);
        assertThat(matching(list("?triageStatus=NEW")).path("startsAt").asText()).isEqualTo(recurrence);
        assertThat(matching(list("?triageStatus=DISMISSED")).path("startsAt").asText()).isEqualTo(START);
    }

    @Test
    void rejectsUnknownEpisodesAndSerializesCompetingDismissals() throws Exception {
        assertThat(send(triage("acknowledgement", START, "")).statusCode()).isEqualTo(404);
        assertThat(send(post(envelope(notification("firing", START, END)))).statusCode()).isEqualTo(204);
        assertThat(send(triage("acknowledgement", "2026-12-15T00:00:00.123456782Z", "")).statusCode())
                .isEqualTo(404);
        var malformed = send(request("/alerts/rejected-input?startsAt=" + START).GET().build());
        assertThat(malformed.statusCode()).isEqualTo(400);
        assertThat(malformed.body()).doesNotContain("rejected-input");
        assertThat(send(triage("acknowledgement", START, "")).statusCode()).isEqualTo(200);

        var first = HTTP.sendAsync(triage("dismissal", START, "&reason=EXPECTED"), HttpResponse.BodyHandlers.ofString());
        var second = HTTP.sendAsync(triage("dismissal", START, "&reason=DUPLICATE"), HttpResponse.BodyHandlers.ofString());
        var results = java.util.List.of(first.get(10, TimeUnit.SECONDS), second.get(10, TimeUnit.SECONDS));
        assertThat(results).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(200, 409);
        var winning = results.stream().filter(response -> response.statusCode() == 200).findFirst().orElseThrow();
        assertThat(detail(START).path("triage")).isEqualTo(json.readTree(winning.body()).path("triage"));
    }

    private JsonNode detail(String start) throws Exception {
        var response = send(request("/alerts/" + fingerprint + "?startsAt=" + start).GET().build());
        assertThat(response.statusCode()).isEqualTo(200);
        return json.readTree(response.body());
    }

    private HttpRequest triage(String suffix, String start, String extra) {
        return request("/alerts/" + fingerprint + "/" + suffix + "?startsAt=" + start + extra)
                .PUT(HttpRequest.BodyPublishers.noBody()).build();
    }

    private String notification(String status, String start, String end) {
        return """
                {"status":"%s","fingerprint":"%s","startsAt":"%s","endsAt":"%s",
                 "labels":{"alertname":"OrdersCheckoutStalled","service":"orders","severity":"warning"},
                 "annotations":{"summary":"ignored-annotation"},"generatorURL":"http://127.0.0.1:9090/graph"}
                """.formatted(status, fingerprint, start, end);
    }

    private String envelope(String entries) {
        return """
                {"version":"4","truncatedAlerts":0,"status":"firing","receiver":"local","alerts":[%s]}
                """.formatted(entries);
    }

    private HttpRequest.Builder request(String path) {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(10));
        if (path.startsWith("/alerts")) {
            request.header("Authorization", "Bearer " + System.getenv("INCIDENT_TEST_ACCESS_TOKEN"));
        }
        return request;
    }

    private HttpRequest post(String body) {
        return request("/webhooks/alertmanager").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private JsonNode list(String params) throws Exception {
        var response = send(request("/alerts" + params).GET().build());
        assertThat(response.statusCode()).isEqualTo(200);
        return json.readTree(response.body());
    }

    private JsonNode matching(JsonNode alerts) {
        for (JsonNode alert : alerts) {
            if (fingerprint.equals(alert.path("fingerprint").asText())) {
                return alert;
            }
        }
        throw new AssertionError("Expected alert was missing from the inbox");
    }

    @Test
    void retriesAnUnacknowledgedNotificationAndMarksItAfterKafkaAcceptsIt() throws Exception {
        assertThat(send(post(envelope(notification("firing", START, END)))).statusCode()).isEqualTo(204);
        String topic = "incident-notifications.v1";
        var observedKeys = new ArrayList<String>();
        var failedKafka = new KafkaTemplate<String, String>(new DefaultKafkaProducerFactory<>(Map.of())) {
            @Override
            public CompletableFuture<SendResult<String, String>> send(String topic, String key, String value) {
                observedKeys.add(key);
                return CompletableFuture.failedFuture(new org.apache.kafka.common.errors.TimeoutException());
            }
        };
        var failingPublisher = new NotificationPublisher(jdbc, failedKafka, json, topic);
        failingPublisher.publishPending();
        failingPublisher.publishPending();
        assertThat(observedKeys).hasSize(1);
        assertThat(jdbc.sql("""
                SELECT published_at IS NULL AND retry_at > UTC_TIMESTAMP(6)
                FROM alert_notification_outbox WHERE fingerprint = ?
                """).param(fingerprint).query(Boolean.class).single()).isTrue();

        jdbc.sql("UPDATE alert_notification_outbox SET retry_at = UTC_TIMESTAMP(6) WHERE fingerprint = ?")
                .param(fingerprint).update();
        var publisher = new NotificationPublisher(jdbc, kafka, json, topic);
        publisher.publishPending();
        publisher.publishPending();

        assertThat(jdbc.sql("""
                SELECT published_at IS NOT NULL AND retry_at IS NULL
                FROM alert_notification_outbox WHERE fingerprint = ?
                """).param(fingerprint).query(Boolean.class).single()).isTrue();

        var factory = new DefaultKafkaConsumerFactory<>(
                KafkaTestUtils.consumerProps(UUID.randomUUID().toString(), "false", broker),
                new StringDeserializer(), new StringDeserializer());
        try (var consumer = factory.createConsumer()) {
            broker.consumeFromAnEmbeddedTopic(consumer, topic);
            var message = KafkaTestUtils.getSingleRecord(consumer, topic, Duration.ofSeconds(10));
            var payload = json.readTree(message.value());
            assertThat(message.key()).isEqualTo(observedKeys.getFirst());
            assertThat(payload.path("eventId").asText()).isEqualTo(message.key());
            assertThat(payload.path("eventType").asText()).isEqualTo("ALERT_FIRING");
            assertThat(payload.path("fingerprint").asText()).isEqualTo(fingerprint);
            assertThat(payload.path("startsAt").asText()).isEqualTo(START);
        }
    }

    private int notificationCount() {
        return jdbc.sql("SELECT COUNT(*) FROM alert_notification_outbox WHERE fingerprint = ?")
                .param(fingerprint).query(Integer.class).single();
    }

    private int count() {
        return jdbc.sql("SELECT COUNT(*) FROM alert_episode WHERE fingerprint = ?")
                .param(fingerprint).query(Integer.class).single();
    }
}
