package com.incidentlab.incidents;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.core.DefaultKafkaProducerFactory;
import org.springframework.kafka.core.KafkaTemplate;
import org.springframework.kafka.support.SendResult;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@EnabledIfEnvironmentVariable(named = "INCIDENTS_TEST_DB_URL", matches = ".+")
@EnabledIfEnvironmentVariable(named = "INCIDENTS_TEST_ALERTS_URL", matches = ".+")
@EnabledIfEnvironmentVariable(named = "INCIDENT_TEST_ACCESS_TOKEN", matches = ".+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class IncidentIntegrationTest {
    private static final HttpClient HTTP = HttpClient.newHttpClient();

    @LocalServerPort int port;
    @Autowired ObjectMapper json;
    @Autowired JdbcClient jdbc;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("INCIDENTS_TEST_DB_URL"));
        registry.add("incidents.alerts-url", () -> System.getenv("INCIDENTS_TEST_ALERTS_URL"));
    }

    @AfterAll
    static void closeClient() {
        HTTP.close();
    }

    @Test
    void createsFromAcknowledgedAlertRecordsResponseAndResolvesWithOneEventEach() throws Exception {
        var primary = alert(true);
        var secondary = alert(true);
        String key = UUID.randomUUID().toString();
        var created = send(create(key, "Checkout stopped", primary));
        String id = id(created);
        assertThat(created.headers().firstValue("Location")).contains("/incidents/" + id);
        assertThat(id(send(create(key, "Checkout stopped", primary)))).isEqualTo(id);

        assertThat(send(link(id, secondary)).statusCode()).isEqualTo(200);
        assertThat(send(link(id, secondary)).statusCode()).isEqualTo(200);
        assertThat(read(get("/incidents/" + id + "/alerts"))).hasSize(2);

        assertThat(read(update(id, "assignment", "team", "checkout")).path("assignedTeam").asText())
                .isEqualTo("checkout");
        assertThat(read(update(id, "impact", "summary", "Some customers could not submit checkout orders.")).path("impactSummary").asText())
                .isEqualTo("Some customers could not submit checkout orders.");
        assertThat(send(update(id, "impact", "summary", "  Some customers could not submit checkout orders.  ")).statusCode()).isEqualTo(200);

        var resolved = send(request("/incidents/" + id + "/resolution").PUT(HttpRequest.BodyPublishers.noBody()).build());
        assertThat(json.readTree(resolved.body()).path("status").asText()).isEqualTo("RESOLVED");
        assertThat(send(request("/incidents/" + id + "/resolution").PUT(HttpRequest.BodyPublishers.noBody()).build()).body())
                .isEqualTo(resolved.body());
        assertThat(send(link(id, secondary)).statusCode()).isEqualTo(200);
        assertThat(send(link(id, alert(true))).statusCode()).isEqualTo(409);
        assertThat(read(get("/incidents/" + id)).path("status").asText()).isEqualTo("RESOLVED");

        var timeline = read(get("/incidents/" + id + "/timeline"));
        assertThat(types(timeline)).containsExactly(
                "CREATED", "ALERT_LINKED", "ALERT_LINKED", "TEAM_ASSIGNED", "IMPACT_UPDATED", "RESOLVED");
        assertThat(timeline.get(1).path("alert").path("fingerprint").asText()).isEqualTo(primary.get("fingerprint"));
        assertThat(timeline.get(2).path("alert").path("fingerprint").asText()).isEqualTo(secondary.get("fingerprint"));
        assertThat(timeline.get(3).path("assignedTeam").asText()).isEqualTo("checkout");
        assertThat(timeline.get(4).path("impactSummary").asText()).isEqualTo("Some customers could not submit checkout orders.");
        long cursor = read(get("/incidents/" + id + "/timeline?limit=1")).get(0).path("eventId").asLong();
        assertThat(types(read(get("/incidents/" + id + "/timeline?after=" + cursor))))
                .containsExactly("ALERT_LINKED", "ALERT_LINKED", "TEAM_ASSIGNED", "IMPACT_UPDATED", "RESOLVED");
    }

    @Test
    void simultaneousManualRequestsWithSameKeyCreateOneIncident() throws Exception {
        String key = UUID.randomUUID().toString();
        var first = HTTP.sendAsync(create(key, "Manual report", null), HttpResponse.BodyHandlers.ofString());
        var second = HTTP.sendAsync(create(key, "Manual report", null), HttpResponse.BodyHandlers.ofString());
        String id = id(first.get(10, TimeUnit.SECONDS));
        assertThat(id(second.get(10, TimeUnit.SECONDS))).isEqualTo(id);
        assertThat(types(read(get("/incidents/" + id + "/timeline")))).containsExactly("CREATED");
        assertThat(send(create(key, "Changed report", null)).statusCode()).isEqualTo(409);
        assertThat(read(get("/incidents?limit=100")).toString()).contains(id);
    }

    @Test
    void rejectsUnacknowledgedAlertsAndRollsBackCreationIfEpisodeAlreadyLinked() throws Exception {
        String blocked = UUID.randomUUID().toString();
        assertThat(send(create(blocked, "Await triage", alert(false))).statusCode()).isEqualTo(409);
        assertThat(incidentCount(blocked)).isZero();

        var acknowledged = alert(true);
        String id = id(send(create(UUID.randomUUID().toString(), "First owner", acknowledged)));
        String duplicate = UUID.randomUUID().toString();
        assertThat(send(create(duplicate, "Second owner", acknowledged)).statusCode()).isEqualTo(409);
        assertThat(incidentCount(duplicate)).isZero();
        assertThat(types(read(get("/incidents/" + id + "/timeline")))).containsExactly("CREATED", "ALERT_LINKED");
    }

    @Test
    void simultaneousLinksToDifferentIncidentsHaveExactlyOneWinner() throws Exception {
        var episode = alert(true);
        String firstId = id(send(create(UUID.randomUUID().toString(), "First incident", null)));
        String secondId = id(send(create(UUID.randomUUID().toString(), "Second incident", null)));
        var first = HTTP.sendAsync(link(firstId, episode), HttpResponse.BodyHandlers.ofString());
        var second = HTTP.sendAsync(link(secondId, episode), HttpResponse.BodyHandlers.ofString());
        int firstStatus = first.get(10, TimeUnit.SECONDS).statusCode();
        int secondStatus = second.get(10, TimeUnit.SECONDS).statusCode();
        assertThat(List.of(firstStatus, secondStatus)).containsExactlyInAnyOrder(200, 409);
        String winner = firstStatus == 200 ? firstId : secondId;
        String loser = firstStatus == 200 ? secondId : firstId;
        assertThat(types(read(get("/incidents/" + winner + "/timeline")))).containsExactly("CREATED", "ALERT_LINKED");
        assertThat(types(read(get("/incidents/" + loser + "/timeline")))).containsExactly("CREATED");
    }

    @Test
    void invalidInputAndUnknownIncidentHaveStableErrors() throws Exception {
        var malformed = send(request("/incidents/rejected-input").GET().build());
        assertThat(malformed.statusCode()).isEqualTo(400);
        assertThat(malformed.body()).doesNotContain("rejected-input");
        assertThat(send(get("/incidents/" + UUID.randomUUID())).statusCode()).isEqualTo(404);
        var invalidBody = send(request("/incidents").header("Idempotency-Key", UUID.randomUUID().toString())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString("""
                        {"title":"x","severity":0}
                        """)).build());
        assertThat(invalidBody.statusCode()).isEqualTo(400);
    }

    @Test
    void concurrentAssignmentRetriesWriteOneEventAndResolvedIncidentRejectsChanges() throws Exception {
        String id = id(send(create(UUID.randomUUID().toString(), "Delivery delays", null)));
        assertThat(send(update(id, "assignment", "team", "Not A Team Slug")).statusCode()).isEqualTo(400);
        assertThat(send(update(id, "impact", "summary", "x".repeat(501))).statusCode()).isEqualTo(400);
        assertThat(send(update(id, "impact", "summary", "   ")).statusCode()).isEqualTo(400);
        assertThat(send(update(UUID.randomUUID().toString(), "assignment", "team", "checkout")).statusCode())
                .isEqualTo(404);

        var first = HTTP.sendAsync(update(id, "assignment", "team", "checkout"), HttpResponse.BodyHandlers.ofString());
        var second = HTTP.sendAsync(update(id, "assignment", "team", "checkout"), HttpResponse.BodyHandlers.ofString());
        assertThat(first.get(10, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        assertThat(second.get(10, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        assertThat(send(update(id, "assignment", "team", "payments-platform")).statusCode()).isEqualTo(200);
        assertThat(send(update(id, "impact", "summary", "Some checkouts timed out.")).statusCode()).isEqualTo(200);
        assertThat(send(update(id, "impact", "summary", "Checkout recovered.")).statusCode()).isEqualTo(200);

        assertThat(send(request("/incidents/" + id + "/resolution").PUT(HttpRequest.BodyPublishers.noBody()).build())
                .statusCode()).isEqualTo(200);
        assertThat(send(update(id, "assignment", "team", "checkout")).statusCode()).isEqualTo(409);
        assertThat(send(update(id, "impact", "summary", "New impact")).statusCode()).isEqualTo(409);
        assertThat(send(update(id, "assignment", "team", "payments-platform")).statusCode()).isEqualTo(200);
        var timeline = read(get("/incidents/" + id + "/timeline"));
        assertThat(types(timeline)).containsExactly(
                "CREATED", "TEAM_ASSIGNED", "TEAM_ASSIGNED", "IMPACT_UPDATED", "IMPACT_UPDATED", "RESOLVED");
        assertThat(timeline.get(1).path("assignedTeam").asText()).isEqualTo("checkout");
        assertThat(timeline.get(2).path("assignedTeam").asText()).isEqualTo("payments-platform");
        assertThat(timeline.get(3).path("impactSummary").asText()).isEqualTo("Some checkouts timed out.");
        assertThat(timeline.get(4).path("impactSummary").asText()).isEqualTo("Checkout recovered.");
    }

    @Test
    void tracksResponseItemsWithIncidentScopedIdsAndImmutableTimelineSnapshots() throws Exception {
        String incident = id(send(create(UUID.randomUUID().toString(), "Orders stalled", null)));
        String other = id(send(create(UUID.randomUUID().toString(), "Unrelated incident", null)));
        String itemId = UUID.randomUUID().toString();
        String endpoint = "response-items/" + itemId;
        String itemPath = "/incidents/" + incident + "/" + endpoint;
        var task = Map.of("kind", "TASK", "summary", "Inspect Orders retries");

        var first = HTTP.sendAsync(put(itemPath, task), HttpResponse.BodyHandlers.ofString());
        var second = HTTP.sendAsync(put(itemPath, task), HttpResponse.BodyHandlers.ofString());
        assertThat(first.get(10, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        assertThat(second.get(10, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        assertThat(send(put(itemPath, Map.of("kind", "MITIGATION", "summary", "Inspect Orders retries"))).statusCode())
                .isEqualTo(409);
        assertThat(send(get("/incidents/" + other + "/" + endpoint)).statusCode()).isEqualTo(404);
        assertThat(send(update(other, endpoint + "/status", "status", "COMPLETED")).statusCode()).isEqualTo(404);
        assertThat(send(put("/incidents/" + other + "/" + endpoint, task)).statusCode()).isEqualTo(200);

        String mitigationPath = "/incidents/" + incident + "/response-items/" + UUID.randomUUID();
        assertThat(send(put(mitigationPath, Map.of("kind", "MITIGATION", "summary", " "))).statusCode())
                .isEqualTo(400);
        assertThat(read(put(mitigationPath, Map.of("kind", "MITIGATION", "summary", "Restore Payments")))
                .path("kind").asText()).isEqualTo("MITIGATION");
        assertThat(read(get("/incidents/" + incident + "/response-items"))).hasSize(2);
        assertThat(read(get("/incidents/" + incident + "/response-items?offset=1&limit=1"))).hasSize(1);

        String status = endpoint + "/status";
        assertThat(read(update(incident, status, "status", "IN_PROGRESS")).path("status").asText())
                .isEqualTo("IN_PROGRESS");
        var complete = HTTP.sendAsync(update(incident, status, "status", "COMPLETED"),
                HttpResponse.BodyHandlers.ofString());
        var retry = HTTP.sendAsync(update(incident, status, "status", "COMPLETED"),
                HttpResponse.BodyHandlers.ofString());
        assertThat(complete.get(10, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        assertThat(retry.get(10, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        assertThat(send(update(incident, status, "status", "OPEN")).statusCode()).isEqualTo(409);

        assertThat(send(request("/incidents/" + incident + "/resolution")
                .PUT(HttpRequest.BodyPublishers.noBody()).build()).statusCode()).isEqualTo(200);
        assertThat(read(put(itemPath, task)).path("status").asText()).isEqualTo("COMPLETED");
        assertThat(send(put("/incidents/" + incident + "/response-items/" + UUID.randomUUID(), task)).statusCode())
                .isEqualTo(409);
        assertThat(send(put(mitigationPath + "/status", Map.of("status", "COMPLETED"))).statusCode()).isEqualTo(409);
        assertThat(read(get(itemPath)).path("status").asText()).isEqualTo("COMPLETED");

        var timeline = read(get("/incidents/" + incident + "/timeline"));
        assertThat(types(timeline)).containsExactly("CREATED", "RESPONSE_ITEM_ADDED", "RESPONSE_ITEM_ADDED",
                "RESPONSE_ITEM_STATUS_CHANGED", "RESPONSE_ITEM_STATUS_CHANGED", "RESOLVED");
        assertThat(timeline.get(0).has("responseItem")).isFalse();
        assertThat(timeline.get(1).path("responseItem").path("status").asText()).isEqualTo("OPEN");
        assertThat(timeline.get(3).path("responseItem").path("status").asText()).isEqualTo("IN_PROGRESS");
        assertThat(timeline.get(4).path("responseItem").path("status").asText()).isEqualTo("COMPLETED");
    }

    @Test
    void savesOneCommanderRecommendationAndLetsOnlyOneConflictingDecisionWin() throws Exception {
        String incident = id(send(create(UUID.randomUUID().toString(), "Checkout degraded", null)));
        String recommendationPath = commanderPath(incident);

        assertThat(send(get(recommendationPath)).statusCode()).isEqualTo(404);
        assertThat(send(evaluateCommander(incident)).statusCode()).isEqualTo(204);
        assertThat(types(read(get("/incidents/" + incident + "/timeline")))).containsExactly("CREATED");
        assertThat(send(update(incident, "impact", "summary", "Customers are unable to check out.")).statusCode())
                .isEqualTo(200);

        var first = HTTP.sendAsync(evaluateCommander(incident), HttpResponse.BodyHandlers.ofString());
        var second = HTTP.sendAsync(evaluateCommander(incident), HttpResponse.BodyHandlers.ofString());
        var firstResult = first.get(10, TimeUnit.SECONDS);
        var secondResult = second.get(10, TimeUnit.SECONDS);
        assertThat(firstResult.statusCode()).isEqualTo(200);
        assertThat(secondResult.statusCode()).isEqualTo(200);
        var saved = json.readTree(firstResult.body());
        assertThat(json.readTree(secondResult.body())).isEqualTo(saved);
        assertThat(saved.path("evidence").path("impactRecorded").asBoolean()).isTrue();
        assertThat(saved.path("reason").asText()).contains("customer-impact")
                .doesNotContain("Customers are unable to check out");
        assertThat(send(update(incident, "impact", "summary", "Checkout has recovered.")).statusCode()).isEqualTo(200);
        assertThat(read(evaluateCommander(incident))).isEqualTo(saved);

        assertThat(send(put(recommendationPath + "/decision", Map.of("decision", "PENDING"))).statusCode())
                .isEqualTo(400);
        var approve = HTTP.sendAsync(put(recommendationPath + "/decision", Map.of("decision", "APPROVED")),
                HttpResponse.BodyHandlers.ofString());
        var dismiss = HTTP.sendAsync(put(recommendationPath + "/decision", Map.of("decision", "DISMISSED")),
                HttpResponse.BodyHandlers.ofString());
        assertThat(List.of(approve.get(10, TimeUnit.SECONDS).statusCode(), dismiss.get(10, TimeUnit.SECONDS).statusCode()))
                .containsExactlyInAnyOrder(200, 409);

        var decided = read(get(recommendationPath));
        String decision = decided.path("decision").asText();
        assertThat(decision).isIn("APPROVED", "DISMISSED");
        assertThat(decided.path("decidedAt").isTextual()).isTrue();
        assertThat(decided.path("evidence")).isEqualTo(saved.path("evidence"));
        assertThat(send(request("/incidents/" + incident + "/resolution")
                .PUT(HttpRequest.BodyPublishers.noBody()).build()).statusCode()).isEqualTo(200);
        assertThat(read(put(recommendationPath + "/decision", Map.of("decision", decision)))).isEqualTo(decided);
        assertThat(types(read(get("/incidents/" + incident + "/timeline")))).containsExactly(
                "CREATED", "IMPACT_UPDATED", "COMMANDER_RECOMMENDED", "IMPACT_UPDATED",
                "COMMANDER_RECOMMENDATION_" + decision, "RESOLVED");
    }

    @Test
    void evaluatesSeverityAgeAndAlertThresholdsForTheRequestedIncident() throws Exception {
        String critical = id(send(create(UUID.randomUUID().toString(), "Critical outage", "CRITICAL", null)));
        var immediate = read(evaluateCommander(critical));
        assertThat(immediate.path("evidence").path("severity").asText()).isEqualTo("CRITICAL");
        assertThat(immediate.path("evidence").path("linkedAlertCount").asLong()).isZero();

        String aged = id(send(create(UUID.randomUUID().toString(), "Persistent outage", null)));
        assertThat(send(put(commanderPath(aged) + "/decision", Map.of("decision", "APPROVED"))).statusCode())
                .isEqualTo(404);
        ageIncident(aged);
        assertThat(read(evaluateCommander(aged)).path("evidence").path("openSeconds").asLong()).isGreaterThanOrEqualTo(900);

        String linked = id(send(create(UUID.randomUUID().toString(), "Multiple alerts", alert(true))));
        assertThat(send(evaluateCommander(linked)).statusCode()).isEqualTo(204);
        assertThat(send(link(linked, alert(true))).statusCode()).isEqualTo(200);
        assertThat(read(evaluateCommander(linked)).path("evidence").path("linkedAlertCount").asLong()).isEqualTo(2);

        String medium = id(send(create(UUID.randomUUID().toString(), "Long-running report", "MEDIUM", null)));
        ageIncident(medium);
        assertThat(send(update(medium, "impact", "summary", "A subset of customers is affected.")).statusCode())
                .isEqualTo(200);
        assertThat(send(evaluateCommander(medium)).statusCode()).isEqualTo(204);

        assertThat(send(request("/incidents/" + critical + "/resolution")
                .PUT(HttpRequest.BodyPublishers.noBody()).build()).statusCode()).isEqualTo(200);
        assertThat(send(put(commanderPath(critical) + "/decision", Map.of("decision", "APPROVED"))).statusCode())
                .isEqualTo(409);
        assertThat(send(request("/incidents/" + medium + "/resolution")
                .PUT(HttpRequest.BodyPublishers.noBody()).build()).statusCode()).isEqualTo(200);
        assertThat(send(evaluateCommander(medium)).statusCode()).isEqualTo(409);
    }

    @Test
    void onlyCommanderApprovalQueuesOneNotification() throws Exception {
        String approved = id(send(create(UUID.randomUUID().toString(), "Approved escalation", "CRITICAL", null)));
        assertThat(send(evaluateCommander(approved)).statusCode()).isEqualTo(200);
        assertThat(commanderNotificationCount(approved)).isZero();
        var approval = put(commanderPath(approved) + "/decision", Map.of("decision", "APPROVED"));
        var first = HTTP.sendAsync(approval, HttpResponse.BodyHandlers.ofString());
        var second = HTTP.sendAsync(approval, HttpResponse.BodyHandlers.ofString());
        assertThat(first.get(10, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        assertThat(second.get(10, TimeUnit.SECONDS).statusCode()).isEqualTo(200);
        assertThat(commanderNotificationCount(approved)).isEqualTo(1);

        String dismissed = id(send(create(UUID.randomUUID().toString(), "Dismissed escalation", "CRITICAL", null)));
        assertThat(send(evaluateCommander(dismissed)).statusCode()).isEqualTo(200);
        assertThat(send(put(commanderPath(dismissed) + "/decision", Map.of("decision", "DISMISSED"))).statusCode())
                .isEqualTo(200);
        assertThat(commanderNotificationCount(dismissed)).isZero();
    }

    @Test
    void publishesCommanderApprovalWithAStableIdAndMinimalPayload() throws Exception {
        String incident = id(send(create(UUID.randomUUID().toString(), "Approved escalation", "CRITICAL", null)));
        assertThat(send(evaluateCommander(incident)).statusCode()).isEqualTo(200);
        assertThat(send(put(commanderPath(incident) + "/decision", Map.of("decision", "APPROVED"))).statusCode())
                .isEqualTo(200);
        long eventId = jdbc.sql("SELECT event_id FROM incident_notification_outbox WHERE incident_id = ?")
                .param(incident).query(Long.class).single();
        String expectedKey = "incident-service:" + eventId;
        var sent = new ArrayList<String>();
        var kafka = new KafkaTemplate<String, String>(new DefaultKafkaProducerFactory<>(Map.of())) {
            @Override
            public CompletableFuture<SendResult<String, String>> send(String topic, String key, String value) {
                if (expectedKey.equals(key)) {
                    sent.add(value);
                }
                return CompletableFuture.completedFuture(null);
            }
        };
        var publisher = new NotificationPublisher(jdbc, kafka, json, "incident-notifications.v1");
        publisher.publishPending();
        publisher.publishPending();

        assertThat(sent).hasSize(1);
        var payload = json.readTree(sent.getFirst());
        assertThat(payload.path("eventId").asText()).isEqualTo(expectedKey);
        assertThat(payload.path("eventType").asText()).isEqualTo("COMMANDER_RECOMMENDATION_APPROVED");
        assertThat(payload.path("incidentId").asText()).isEqualTo(incident);
        assertThat(payload.path("occurredAt").asText()).isNotBlank();
        assertThat(payload.size()).isEqualTo(4);
        assertThat(jdbc.sql("SELECT published_at IS NOT NULL FROM incident_notification_outbox WHERE event_id = ?")
                .param(eventId).query(Boolean.class).single()).isTrue();
    }

    private int commanderNotificationCount(String id) {
        return jdbc.sql("SELECT COUNT(*) FROM incident_notification_outbox WHERE incident_id = ?")
                .param(id).query(Integer.class).single();
    }

    private void ageIncident(String id) {
        jdbc.sql("UPDATE incident SET created_at = UTC_TIMESTAMP(6) - INTERVAL 15 MINUTE WHERE incident_id = ?")
                .param(id).update();
    }

    private String commanderPath(String id) {
        return "/incidents/" + id + "/commander-recommendation";
    }

    private HttpRequest evaluateCommander(String id) {
        return request(commanderPath(id)).PUT(HttpRequest.BodyPublishers.noBody()).build();
    }

    private HttpRequest put(String path, Map<String, String> fields) throws Exception {
        return request(path).header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(fields))).build();
    }

    private HttpRequest update(String id, String endpoint, String property, String value) throws Exception {
        String body = json.writeValueAsString(Map.of(property, value));
        return request("/incidents/" + id + "/" + endpoint).header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(body)).build();
    }

    private Map<String, String> alert(boolean acknowledge) throws Exception {
        String fingerprint = UUID.randomUUID().toString().replace("-", "").substring(0, 16);
        String startsAt = "2026-12-16T00:00:00.123456789Z";
        String base = System.getenv("INCIDENTS_TEST_ALERTS_URL");
        String payload = """
                {"version":"4","alerts":[{"fingerprint":"%s","startsAt":"%s","status":"firing",
                  "labels":{"alertname":"CheckoutStalled","service":"orders"}}]}
                """.formatted(fingerprint, startsAt);
        assertThat(send(http(base + "/webhooks/alertmanager").header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(payload)).build()).statusCode()).isEqualTo(204);
        if (acknowledge) {
            assertThat(send(http(base + "/alerts/" + fingerprint + "/acknowledgement?startsAt=" + startsAt)
                    .PUT(HttpRequest.BodyPublishers.noBody()).build()).statusCode()).isEqualTo(200);
        }
        return Map.of("fingerprint", fingerprint, "startsAt", startsAt);
    }

    private HttpRequest create(String key, String title, Map<String, String> alert) throws Exception {
        return create(key, title, "HIGH", alert);
    }

    private HttpRequest create(String key, String title, String severity, Map<String, String> alert) throws Exception {
        var body = json.createObjectNode().put("title", title).put("severity", severity);
        if (alert != null) {
            body.set("alert", json.valueToTree(alert));
        }
        return request("/incidents").header("Idempotency-Key", key).header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
    }

    private HttpRequest link(String id, Map<String, String> alert) {
        return request("/incidents/" + id + "/alerts/" + alert.get("fingerprint") + "?startsAt=" + alert.get("startsAt"))
                .PUT(HttpRequest.BodyPublishers.noBody()).build();
    }

    private HttpRequest get(String path) {
        return request(path).GET().build();
    }

    private HttpRequest.Builder request(String path) {
        return http("http://127.0.0.1:" + port + path);
    }

    private HttpRequest.Builder http(String url) {
        var uri = URI.create(url);
        var request = HttpRequest.newBuilder(uri).timeout(Duration.ofSeconds(10));
        if (!"/webhooks/alertmanager".equals(uri.getPath())) {
            request.header("Authorization", "Bearer " + System.getenv("INCIDENT_TEST_ACCESS_TOKEN"));
        }
        return request;
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private String id(HttpResponse<String> response) throws Exception {
        assertThat(response.statusCode()).isEqualTo(201);
        return UUID.fromString(json.readTree(response.body()).path("incidentId").asText()).toString();
    }

    private JsonNode read(HttpRequest request) throws Exception {
        var response = send(request);
        assertThat(response.statusCode()).isEqualTo(200);
        return json.readTree(response.body());
    }

    private List<String> types(JsonNode timeline) {
        var types = new ArrayList<String>();
        for (var entry : timeline) {
            types.add(entry.path("type").asText());
        }
        return types;
    }

    private int incidentCount(String key) {
        return jdbc.sql("SELECT COUNT(*) FROM incident WHERE request_key = ?").param(key).query(Integer.class).single();
    }
}
