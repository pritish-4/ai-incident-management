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

    private HttpRequest request(UUID orderId, UUID productId, int quantity) {
        return HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/reservations/" + orderId))
                .timeout(Duration.ofSeconds(8))
                .header("Content-Type", "application/json")
                .PUT(HttpRequest.BodyPublishers.ofString(
                        "{\"productId\":\"%s\",\"quantity\":%d}".formatted(productId, quantity)))
                .build();
    }
}
