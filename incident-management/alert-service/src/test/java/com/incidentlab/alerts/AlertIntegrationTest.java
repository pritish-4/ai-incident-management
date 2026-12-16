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
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@EnabledIfEnvironmentVariable(named = "ALERTS_TEST_DB_URL", matches = ".+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class AlertIntegrationTest {
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final String START = "2026-12-15T00:00:00.123456781Z";
    private static final String END = "2026-12-15T00:01:00Z";

    private final String fingerprint = UUID.randomUUID().toString().replace("-", "").substring(0, 16);

    @LocalServerPort int port;
    @Autowired JdbcClient jdbc;
    @Autowired ObjectMapper json;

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
        assertThat(matching(list("?status=FIRING&limit=100")).path("startsAt").asText())
                .isEqualTo("2026-12-15T00:02:00Z");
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
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path)).timeout(Duration.ofSeconds(10));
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

    private int count() {
        return jdbc.sql("SELECT COUNT(*) FROM alert_episode WHERE fingerprint = ?")
                .param(fingerprint).query(Integer.class).single();
    }
}
