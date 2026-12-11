package com.incidentlab.payments;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@EnabledIfEnvironmentVariable(named = "PAYMENTS_TEST_DB_URL", matches = ".+")
@ExtendWith(OutputCaptureExtension.class)
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class PaymentIntegrationTest {
    private final UUID attemptId = UUID.randomUUID();

    @LocalServerPort
    int port;

    @Autowired
    JdbcClient jdbc;

    @DynamicPropertySource
    static void database(DynamicPropertyRegistry properties) {
        properties.add("spring.datasource.url", () -> System.getenv("PAYMENTS_TEST_DB_URL"));
    }

    @AfterEach
    void cleanUp() {
        jdbc.sql("DELETE FROM payment_attempt WHERE attempt_id = ?").param(attemptId.toString()).update();
    }

    @Test
    void concurrentAuthorizationTimesOutOnlyOnceAndCanBeRecovered() throws Exception {
        try (HttpClient client = HttpClient.newHttpClient()) {
            var request = authorize(1999, "USD", "TIMEOUT_AFTER_APPROVAL");
            var first = client.sendAsync(request, HttpResponse.BodyHandlers.ofString());
            var second = client.sendAsync(request, HttpResponse.BodyHandlers.ofString());
            var firstResult = first.get(10, TimeUnit.SECONDS);
            var secondResult = second.get(10, TimeUnit.SECONDS);
            assertThat(new int[]{firstResult.statusCode(), secondResult.statusCode()})
                    .containsExactlyInAnyOrder(504, 200);

            var authorized = firstResult.statusCode() == 200 ? firstResult : secondResult;
            assertThat(authorized.body()).contains("\"status\":\"AUTHORIZED\"");
            assertThat(send(client, request).body()).isEqualTo(authorized.body());
            assertThat(send(client, request("", "GET", null)).body()).isEqualTo(authorized.body());
            assertThat(jdbc.sql("SELECT COUNT(*) FROM payment_attempt WHERE attempt_id = ?")
                    .param(attemptId.toString()).query(Integer.class).single()).isEqualTo(1);
        }
    }

    @Test
    void voidIsIdempotentAndReplayingAuthorizationDoesNotReopenIt() throws Exception {
        try (HttpClient client = HttpClient.newHttpClient()) {
            var authorization = authorize(1999, "USD", "APPROVE");
            var voidRequest = request("/void", "PUT", null);
            assertThat(send(client, request("", "GET", null)).statusCode()).isEqualTo(404);
            assertThat(send(client, voidRequest).statusCode()).isEqualTo(404);
            assertThat(send(client, authorization).body()).contains("\"status\":\"AUTHORIZED\"");
            var voided = send(client, voidRequest);
            assertThat(voided.statusCode()).isEqualTo(200);
            assertThat(voided.body()).contains("\"status\":\"VOIDED\"");
            assertThat(send(client, voidRequest).body()).isEqualTo(voided.body());
            assertThat(send(client, authorization).body()).isEqualTo(voided.body());
            assertThat(send(client, request("", "GET", null)).body()).isEqualTo(voided.body());
        }
    }

    @Test
    void declineIsPersistedAndConflictingRequestsLeaveItIntact() throws Exception {
        try (HttpClient client = HttpClient.newHttpClient()) {
            var declined = send(client, authorize(1999, "USD", "DECLINE"));
            assertThat(declined.statusCode()).isEqualTo(200);
            assertThat(declined.body()).contains("\"status\":\"DECLINED\"");
            assertThat(send(client, authorize(2000, "USD", "DECLINE")).statusCode()).isEqualTo(409);
            assertThat(send(client, authorize(1999, "INR", "DECLINE")).statusCode()).isEqualTo(409);
            assertThat(send(client, authorize(1999, "USD", "APPROVE")).statusCode()).isEqualTo(409);
            assertThat(send(client, request("/void", "PUT", null)).statusCode()).isEqualTo(409);
            assertThat(send(client, authorize(1999, "USD", "DECLINE")).body()).isEqualTo(declined.body());
        }
    }

    @Test
    void rejectsInvalidAndUnexpectedFieldsWithoutEchoingOrLoggingThem(CapturedOutput output) throws Exception {
        String untrusted = "fake-sensitive-input";
        try (HttpClient client = HttpClient.newHttpClient()) {
            assertThat(send(client, authorize(0, "USD", "APPROVE")).statusCode()).isEqualTo(400);
            var invalid = send(client, authorize(1999, untrusted, "APPROVE"));
            assertThat(invalid.statusCode()).isEqualTo(400);
            assertThat(invalid.body()).contains("Invalid payment request.").doesNotContain(untrusted);

            var invalidPath = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/payments/" + untrusted))
                    .timeout(Duration.ofSeconds(8)).GET().build();
            var invalidId = send(client, invalidPath);
            assertThat(invalidId.statusCode()).isEqualTo(400);
            assertThat(invalidId.body()).doesNotContain(untrusted);
            for (String body : new String[]{
                    """
                    {"amountMinor":1.5,"currency":"USD","scenario":"APPROVE"}
                    """,
                    """
                    {"amountMinor":1999,"currency":"USD","scenario":0}
                    """,
                    """
                    {"amountMinor":1999,"currency":"USD","scenario":"APPROVE","unexpected":true}
                    """
            }) {
                assertThat(send(client, request("", "PUT", body)).statusCode()).isEqualTo(400);
            }
            assertThat(send(client, request("", "GET", null)).statusCode()).isEqualTo(404);
        }
        assertThat(output.getAll()).doesNotContain(untrusted);
    }

    private HttpRequest authorize(long amount, String currency, String scenario) {
        return request("", "PUT", """
                {"amountMinor":%d,"currency":"%s","scenario":"%s"}
                """.formatted(amount, currency, scenario));
    }

    private HttpRequest request(String suffix, String method, String body) {
        var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + "/payments/" + attemptId + suffix))
                .timeout(Duration.ofSeconds(8));
        if (body == null) {
            return builder.method(method, HttpRequest.BodyPublishers.noBody()).build();
        }
        return builder.header("Content-Type", "application/json")
                .method(method, HttpRequest.BodyPublishers.ofString(body)).build();
    }

    private HttpResponse<String> send(HttpClient client, HttpRequest request) throws Exception {
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
