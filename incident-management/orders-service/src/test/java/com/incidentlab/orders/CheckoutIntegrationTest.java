package com.incidentlab.orders;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import io.micrometer.core.instrument.MeterRegistry;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.sql.DriverManager;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.test.autoconfigure.actuate.observability.AutoConfigureObservability;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@EnabledIfEnvironmentVariable(named = "ORDERS_TEST_DB_URL", matches = ".+")
@EnabledIfEnvironmentVariable(named = "ORDERS_TEST_INVENTORY_URL", matches = ".+")
@EnabledIfEnvironmentVariable(named = "ORDERS_TEST_PAYMENTS_URL", matches = ".+")
@EnabledIfEnvironmentVariable(named = "INVENTORY_TEST_DB_URL", matches = ".+")
@EnabledIfEnvironmentVariable(named = "PAYMENTS_TEST_DB_URL", matches = ".+")
@AutoConfigureObservability
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"checkout.poll-delay=3600000", "management.server.port=0"})
class CheckoutIntegrationTest {
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private final List<UUID> orderIds = new ArrayList<>();
    private final UUID product = UUID.randomUUID();
    private boolean fixturesAllowed;

    @LocalServerPort int port;
    @Value("${local.management.port}") int metricsPort;
    @Autowired ObjectMapper json;
    @Autowired CheckoutWorker worker;
    @Autowired OrderRepository orders;
    @Autowired JdbcClient jdbc;
    @Autowired CheckoutMetrics metrics;
    @Autowired MeterRegistry meters;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("spring.datasource.url", () -> System.getenv("ORDERS_TEST_DB_URL"));
        registry.add("checkout.inventory-url", () -> System.getenv("ORDERS_TEST_INVENTORY_URL"));
        registry.add("checkout.payments-url", () -> System.getenv("ORDERS_TEST_PAYMENTS_URL"));
    }

    @AfterAll
    static void closeClient() {
        HTTP.close();
    }

    @BeforeEach
    void requireEmptyOrdersSchema() {
        assertThat(jdbc.sql("SELECT EXISTS(SELECT 1 FROM checkout_order)").query(Boolean.class).single())
                .as("Use an empty disposable Orders test schema")
                .isFalse();
        fixturesAllowed = true;
    }

    @AfterEach
    void cleanUp() throws Exception {
        if (!fixturesAllowed) {
            return;
        }
        for (UUID orderId : orderIds) {
            jdbc.sql("DELETE FROM checkout_order WHERE order_id = ?").param(orderId.toString()).update();
            execute("INVENTORY", "DELETE FROM inventory_reservation WHERE order_id = ?", orderId);
            execute("PAYMENTS", "DELETE FROM payment_attempt WHERE attempt_id = ?", orderId);
        }
        execute("INVENTORY", "DELETE FROM product_stock WHERE product_id = ?", product);
    }

    @Test
    void acceptsOneOrderPerKeyAndRejectsAChangedRequest() throws Exception {
        UUID key = UUID.randomUUID();
        var first = HTTP.sendAsync(request(key, "APPROVE", 1), HttpResponse.BodyHandlers.ofString());
        var second = HTTP.sendAsync(request(key, "APPROVE", 1), HttpResponse.BodyHandlers.ofString());
        var response = first.get();
        var duplicate = second.get();
        UUID order = accepted(response);
        assertThat(accepted(duplicate)).isEqualTo(order);
        assertThat(json.readTree(response.body()).path("status").asText()).isEqualTo("PENDING");
        assertThat(send(request(key, "APPROVE", 2)).statusCode()).isEqualTo(409);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM checkout_order WHERE request_key = ?")
                .param(key.toString()).query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void onlyOneOrderCanBuyTheLastUnit() throws Exception {
        seedOneUnit();
        UUID first = create("APPROVE");
        UUID second = create("APPROVE");

        for (int run = 0; run < 3; run++) {
            worker.processDueOrders();
        }

        assertThat(List.of(status(first), status(second))).containsExactlyInAnyOrder("CONFIRMED", "CANCELLED");
        UUID winner = "CONFIRMED".equals(status(first)) ? first : second;
        UUID loser = winner.equals(first) ? second : first;
        assertThat(field(inventory(winner), "status")).isEqualTo("COMMITTED");
        assertThat(field(payment(winner), "status")).isEqualTo("AUTHORIZED");
        assertThat(payment(loser).statusCode()).isEqualTo(404);
        assertThat(stock()).isZero();
    }

    @Test
    void timeoutAfterApprovalRecoversUsingTheSamePaymentAttempt() throws Exception {
        var retries = meters.get("checkout.orders.retries").tag("step", "authorize").counter();
        var duration = meters.get("checkout.orders.duration").tag("outcome", "confirmed").timer();
        double retriesBefore = retries.count();
        long confirmationsBefore = duration.count();
        seedOneUnit();
        UUID order = create("TIMEOUT_AFTER_APPROVAL");
        worker.processDueOrders();
        worker.processDueOrders();

        assertThat(field(lookup(order), "step")).isEqualTo("AUTHORIZE");
        assertThat(field(payment(order), "status")).isEqualTo("AUTHORIZED");
        // Make the retry due immediately so this test does not depend on sleeping.
        expireClaim(order);
        worker.processDueOrders();
        worker.processDueOrders();

        assertThat(status(order)).isEqualTo("CONFIRMED");
        assertThat(field(inventory(order), "status")).isEqualTo("COMMITTED");
        assertThat(field(payment(order), "status")).isEqualTo("AUTHORIZED");
        assertThat(count("PAYMENTS", "SELECT COUNT(*) FROM payment_attempt WHERE attempt_id = ?", order)).isEqualTo(1);
        assertThat(retries.count()).isEqualTo(retriesBefore + 1);
        assertThat(duration.count()).isEqualTo(confirmationsBefore + 1);
        assertThat(stock()).isZero();
    }

    @Test
    void samplesPendingAgeAndExposesOnlyPrometheusOnManagementPort() throws Exception {
        UUID order = create("APPROVE");
        jdbc.sql("""
                UPDATE checkout_order SET created_at = DATE_SUB(UTC_TIMESTAMP(6), INTERVAL 45 SECOND)
                WHERE order_id = ?
                """).param(order.toString()).update();
        metrics.samplePending();
        assertThat(meters.get("checkout.orders.pending").gauge().value()).isEqualTo(1);
        assertThat(meters.get("checkout.orders.pending.oldest").gauge().value()).isGreaterThanOrEqualTo(45);

        String management = "http://127.0.0.1:" + metricsPort + "/actuator/";
        var scrape = get(management + "prometheus");
        assertThat(scrape.statusCode()).isEqualTo(200);
        assertThat(scrape.body()).contains("checkout_orders_pending_oldest_seconds",
                "checkout_orders_retries_total", "checkout_orders_duration_seconds_count")
                .doesNotContain(order.toString());
        assertThat(get(management + "env").statusCode()).isEqualTo(404);
        assertThat(get(base() + "/actuator/prometheus").statusCode()).isEqualTo(404);

        worker.processDueOrders(); // No stock fixture, so the order is cancelled.
        metrics.samplePending();
        assertThat(meters.get("checkout.orders.pending").gauge().value()).isZero();
        assertThat(meters.get("checkout.orders.pending.oldest").gauge().value()).isZero();
    }

    @Test
    void decliningPaymentReleasesTheReservation() throws Exception {
        seedOneUnit();
        UUID order = create("DECLINE");
        for (int run = 0; run < 3; run++) {
            worker.processDueOrders();
        }
        assertThat(status(order)).isEqualTo("CANCELLED");
        assertThat(field(lookup(order), "reason")).isEqualTo("PAYMENT_DECLINED");
        assertThat(field(inventory(order), "status")).isEqualTo("RELEASED");
        assertThat(stock()).isEqualTo(1);
    }

    @Test
    void voidsOnlyAfterInventoryReportsTheReservationWasReleased() throws Exception {
        seedOneUnit();
        UUID order = create("APPROVE");
        worker.processDueOrders();
        worker.processDueOrders();
        assertThat(field(payment(order), "status")).isEqualTo("AUTHORIZED");

        assertThat(field(inventoryChange(order, "/release"), "status")).isEqualTo("RELEASED");
        worker.processDueOrders();
        worker.processDueOrders();

        assertThat(status(order)).isEqualTo("CANCELLED");
        assertThat(field(lookup(order), "reason")).isEqualTo("INVENTORY_COMMIT_FAILED");
        assertThat(field(payment(order), "status")).isEqualTo("VOIDED");
        assertThat(stock()).isEqualTo(1);
    }

    @Test
    void expiredWorkerClaimRecoversACommitWhoseResponseWasLost() throws Exception {
        seedOneUnit();
        UUID order = create("APPROVE");
        worker.processDueOrders();
        worker.processDueOrders();
        var candidate = orders.find(order).orElseThrow();
        assertThat(candidate.step()).isEqualTo(CheckoutOrder.Step.COMMIT);
        assertThat(orders.claim(candidate)).isTrue();
        assertThat(orders.claim(candidate)).isFalse();

        assertThat(field(inventoryChange(order, "/commit"), "status")).isEqualTo("COMMITTED");
        assertThat(status(order)).isEqualTo("PENDING");
        expireClaim(order);
        worker.processDueOrders();
        // The original worker's delayed result must not undo the recovered decision.
        orders.completeClaim(candidate, CheckoutOrder.Step.NEEDS_ATTENTION,
                CheckoutOrder.Reason.DEPENDENCY_CONFLICT, false);

        assertThat(status(order)).isEqualTo("CONFIRMED");
        assertThat(field(payment(order), "status")).isEqualTo("AUTHORIZED");
        assertThat(stock()).isZero();
    }

    @Test
    void rejectsInvalidIdentifiersAndUnknownFieldsWithoutEchoingInput() throws Exception {
        String untrusted = "fake-sensitive-input";
        var invalid = send(HttpRequest.newBuilder(URI.create(base() + "/orders/" + untrusted)).GET().build());
        assertThat(invalid.statusCode()).isEqualTo(400);
        assertThat(invalid.body()).doesNotContain(untrusted);
        UUID key = UUID.randomUUID();
        String body = """
                {"productId":"%s","quantity":1,"amountMinor":1999,"currency":"USD",
                 "scenario":"APPROVE","%s":true}
                """.formatted(product, untrusted);
        var badBody = send(post(key, body));
        assertThat(badBody.statusCode()).isEqualTo(400);
        assertThat(badBody.body()).doesNotContain(untrusted);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM checkout_order WHERE request_key = ?")
                .param(key.toString()).query(Integer.class).single()).isZero();
    }

    private UUID create(String scenario) throws Exception {
        return accepted(send(request(UUID.randomUUID(), scenario, 1)));
    }

    private UUID accepted(HttpResponse<String> response) throws Exception {
        assertThat(response.statusCode()).isEqualTo(202);
        UUID order = UUID.fromString(field(response, "orderId"));
        orderIds.add(order);
        assertThat(response.headers().firstValue("Location")).contains("/orders/" + order);
        return order;
    }

    private HttpRequest request(UUID key, String scenario, int quantity) {
        String body = """
                {"productId":"%s","quantity":%d,"amountMinor":1999,"currency":"USD","scenario":"%s"}
                """.formatted(product, quantity, scenario);
        return post(key, body);
    }

    private HttpRequest post(UUID key, String body) {
        return HttpRequest.newBuilder(URI.create(base() + "/orders")).timeout(Duration.ofSeconds(10))
                .header("Content-Type", "application/json").header("Idempotency-Key", key.toString())
                .POST(HttpRequest.BodyPublishers.ofString(body)).build();
    }

    private String base() {
        return "http://127.0.0.1:" + port;
    }

    private String status(UUID id) throws Exception {
        return field(lookup(id), "status");
    }

    private HttpResponse<String> lookup(UUID id) throws Exception {
        return get(base() + "/orders/" + id);
    }

    private HttpResponse<String> inventory(UUID id) throws Exception {
        return get(System.getenv("ORDERS_TEST_INVENTORY_URL") + "/reservations/" + id);
    }

    private HttpResponse<String> inventoryChange(UUID id, String action) throws Exception {
        String url = System.getenv("ORDERS_TEST_INVENTORY_URL") + "/reservations/" + id + action;
        return send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10))
                .PUT(HttpRequest.BodyPublishers.noBody()).build());
    }

    private HttpResponse<String> payment(UUID id) throws Exception {
        return get(System.getenv("ORDERS_TEST_PAYMENTS_URL") + "/payments/" + id);
    }

    private HttpResponse<String> get(String url) throws Exception {
        return send(HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(10)).GET().build());
    }

    private HttpResponse<String> send(HttpRequest request) throws Exception {
        return HTTP.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private String field(HttpResponse<String> response, String field) throws Exception {
        assertThat(response.statusCode()).isBetween(200, 299);
        JsonNode value = json.readTree(response.body()).get(field);
        assertThat(value).isNotNull();
        return value.asText();
    }

    private void expireClaim(UUID order) {
        jdbc.sql("UPDATE checkout_order SET next_action_at = UTC_TIMESTAMP(6) WHERE order_id = ?")
                .param(order.toString()).update();
    }

    private void seedOneUnit() throws Exception {
        execute("INVENTORY", "INSERT INTO product_stock (product_id, available_quantity) VALUES (?, 1)", product);
    }

    private int stock() throws Exception {
        return count("INVENTORY", "SELECT available_quantity FROM product_stock WHERE product_id = ?", product);
    }

    private void execute(String service, String sql, UUID id) throws Exception {
        try (var connection = connect(service); var statement = connection.prepareStatement(sql)) {
            statement.setString(1, id.toString());
            statement.executeUpdate();
        }
    }

    private int count(String service, String sql, UUID id) throws Exception {
        try (var connection = connect(service); var statement = connection.prepareStatement(sql)) {
            statement.setString(1, id.toString());
            try (var rows = statement.executeQuery()) {
                assertThat(rows.next()).isTrue();
                return rows.getInt(1);
            }
        }
    }

    private java.sql.Connection connect(String service) throws Exception {
        return DriverManager.getConnection(System.getenv(service + "_TEST_DB_URL"),
                System.getenv(service + "_DB_USER"), System.getenv(service + "_DB_PASSWORD"));
    }
}
