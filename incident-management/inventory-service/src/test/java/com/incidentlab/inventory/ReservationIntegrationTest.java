package com.incidentlab.inventory;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@EnabledIfEnvironmentVariable(named = "INVENTORY_TEST_DB_URL", matches = ".+")
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ReservationIntegrationTest {
    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> System.getenv("INVENTORY_TEST_DB_URL"));
    }

    @Test
    void onlyOneOrderReservesTheLastUnitAndRetriesReturnTheOriginalResult() throws Exception {
        UUID productId = UUID.randomUUID();
        UUID firstOrder = UUID.randomUUID();
        UUID secondOrder = UUID.randomUUID();
        jdbc.sql("INSERT INTO product_stock (product_id, available_quantity) VALUES (?, 1)")
                .param(productId.toString()).update();

        try (HttpClient client = HttpClient.newHttpClient()) {
            var first = client.sendAsync(request(firstOrder, productId, 1), HttpResponse.BodyHandlers.ofString());
            var second = client.sendAsync(request(secondOrder, productId, 1), HttpResponse.BodyHandlers.ofString());
            var firstResult = first.get(10, TimeUnit.SECONDS);
            var secondResult = second.get(10, TimeUnit.SECONDS);
            assertThat(new int[]{firstResult.statusCode(), secondResult.statusCode()})
                    .containsExactlyInAnyOrder(200, 409);

            UUID winner = firstResult.statusCode() == 200 ? firstOrder : secondOrder;
            UUID loser = firstResult.statusCode() == 409 ? firstOrder : secondOrder;
            var original = firstResult.statusCode() == 200 ? firstResult : secondResult;
            var retry = client.send(request(winner, productId, 1), HttpResponse.BodyHandlers.ofString());
            assertThat(retry.statusCode()).isEqualTo(200);
            assertThat(retry.body()).isEqualTo(original.body());
            assertThat(client.send(request(loser, productId, 1), HttpResponse.BodyHandlers.ofString()).statusCode())
                    .isEqualTo(409);
            var changed = client.send(request(winner, productId, 2), HttpResponse.BodyHandlers.ofString());
            assertThat(changed.statusCode()).isEqualTo(409);
            assertThat(changed.body()).contains("different details");
            assertThat(jdbc.sql("SELECT available_quantity FROM product_stock WHERE product_id = ?")
                    .param(productId.toString()).query(Integer.class).single()).isZero();
        } finally {
            jdbc.sql("DELETE FROM inventory_reservation WHERE order_id IN (?, ?)")
                    .param(firstOrder.toString()).param(secondOrder.toString()).update();
            jdbc.sql("DELETE FROM product_stock WHERE product_id = ?").param(productId.toString()).update();
        }
    }

    @Test
    void releasesRestoreStockOnceAndLookupsReturnTheCurrentState() throws Exception {
        UUID productId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        seed(productId);

        try (HttpClient client = HttpClient.newHttpClient()) {
            var missing = send(client, lifecycleRequest(orderId, ""));
            assertThat(missing.statusCode()).isEqualTo(404);
            assertThat(missing.headers().firstValue("Cache-Control")).contains("no-store");
            assertThat(send(client, lifecycleRequest(orderId, "/commit")).statusCode()).isEqualTo(404);
            assertThat(send(client, lifecycleRequest(orderId, "/release")).statusCode()).isEqualTo(404);
            assertThat(send(client, request(orderId, productId, 1)).statusCode()).isEqualTo(200);
            var lookup = send(client, lifecycleRequest(orderId, ""));
            assertThat(lookup.statusCode()).isEqualTo(200);
            assertThat(lookup.headers().firstValue("Cache-Control")).contains("no-store");
            assertThat(lookup.body()).contains("\"status\":\"RESERVED\"");

            var release = send(client, lifecycleRequest(orderId, "/release"));
            assertThat(release.statusCode()).isEqualTo(200);
            assertThat(release.body()).contains("\"status\":\"RELEASED\"");
            assertThat(send(client, lifecycleRequest(orderId, "/release"))).satisfies(retry -> {
                assertThat(retry.statusCode()).isEqualTo(200);
                assertThat(retry.body()).isEqualTo(release.body());
            });
            assertThat(send(client, lifecycleRequest(orderId, "")).body()).isEqualTo(release.body());
            assertThat(send(client, lifecycleRequest(orderId, "/commit")).statusCode()).isEqualTo(409);
            assertThat(send(client, request(orderId, productId, 1)).statusCode()).isEqualTo(409);
            assertThat(available(productId)).isEqualTo(1);
        } finally {
            cleanup(productId, orderId);
        }
    }

    @Test
    void committingKeepsStockDeductedAndRejectsRelease() throws Exception {
        UUID productId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        seed(productId);

        try (HttpClient client = HttpClient.newHttpClient()) {
            assertThat(send(client, request(orderId, productId, 1)).statusCode()).isEqualTo(200);
            var commit = send(client, lifecycleRequest(orderId, "/commit"));
            assertThat(commit.statusCode()).isEqualTo(200);
            assertThat(commit.body()).contains("\"status\":\"COMMITTED\"");
            var retry = send(client, lifecycleRequest(orderId, "/commit"));
            assertThat(retry.statusCode()).isEqualTo(200);
            assertThat(retry.body()).isEqualTo(commit.body());
            assertThat(send(client, request(orderId, productId, 1)).body()).isEqualTo(commit.body());
            assertThat(send(client, lifecycleRequest(orderId, "/release")).statusCode()).isEqualTo(409);
            assertThat(available(productId)).isZero();
        } finally {
            cleanup(productId, orderId);
        }
    }

    @Test
    void commitAndReleaseCannotBothWinAndTheWinnerCanBeRetried() throws Exception {
        UUID productId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        seed(productId);

        try (HttpClient client = HttpClient.newHttpClient()) {
            assertThat(send(client, request(orderId, productId, 1)).statusCode()).isEqualTo(200);
            var commitRequest = lifecycleRequest(orderId, "/commit");
            var releaseRequest = lifecycleRequest(orderId, "/release");
            var commit = client.sendAsync(commitRequest, HttpResponse.BodyHandlers.ofString());
            var release = client.sendAsync(releaseRequest, HttpResponse.BodyHandlers.ofString());
            var committed = commit.get(10, TimeUnit.SECONDS);
            var released = release.get(10, TimeUnit.SECONDS);
            assertThat(new int[]{committed.statusCode(), released.statusCode()})
                    .containsExactlyInAnyOrder(200, 409);

            boolean commitWon = committed.statusCode() == 200;
            var winner = commitWon ? committed : released;
            var retry = send(client, commitWon ? commitRequest : releaseRequest);
            assertThat(retry.statusCode()).isEqualTo(200);
            assertThat(retry.body()).isEqualTo(winner.body())
                    .contains(commitWon ? "\"status\":\"COMMITTED\"" : "\"status\":\"RELEASED\"");
            assertThat(send(client, lifecycleRequest(orderId, "")).body()).isEqualTo(winner.body());
            assertThat(available(productId)).isEqualTo(commitWon ? 0 : 1);
        } finally {
            cleanup(productId, orderId);
        }
    }

    private void seed(UUID productId) {
        jdbc.sql("INSERT INTO product_stock (product_id, available_quantity) VALUES (?, 1)")
                .param(productId.toString()).update();
    }

    private int available(UUID productId) {
        return jdbc.sql("SELECT available_quantity FROM product_stock WHERE product_id = ?")
                .param(productId.toString()).query(Integer.class).single();
    }

    private void cleanup(UUID productId, UUID orderId) {
        jdbc.sql("DELETE FROM inventory_reservation WHERE order_id = ?").param(orderId.toString()).update();
        jdbc.sql("DELETE FROM product_stock WHERE product_id = ?").param(productId.toString()).update();
    }

    private HttpResponse<String> send(HttpClient client, HttpRequest request) throws Exception {
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private HttpRequest lifecycleRequest(UUID orderId, String action) {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/reservations/" + orderId + action))
                .timeout(Duration.ofSeconds(8));
        return action.isEmpty() ? builder.GET().build() : builder.PUT(HttpRequest.BodyPublishers.noBody()).build();
    }

    private HttpRequest request(UUID orderId, UUID productId, int quantity) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/reservations/" + orderId))
                .timeout(Duration.ofSeconds(8))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(
                        "{\"productId\":\"%s\",\"quantity\":%d}".formatted(productId, quantity)))
                .build();
    }
}
