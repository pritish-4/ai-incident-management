package com.incidentlab.notifications;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.kafka.test.EmbeddedKafkaBroker;
import org.springframework.kafka.test.context.EmbeddedKafka;
import org.springframework.kafka.test.utils.KafkaTestUtils;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

@EnabledIfEnvironmentVariable(named = "NOTIFICATIONS_TEST_DB_URL", matches = ".+")
@EmbeddedKafka(kraft = true, partitions = 1, topics = "incident-notifications.v1",
        bootstrapServersProperty = "notifications.bootstrap-servers")
@SpringBootTest
class NotificationIntegrationTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String TOPIC = "incident-notifications.v1";
    private static final String ALERT = "alert-service:42";
    private static final String COMMANDER = "incident-service:17";
    private static final String STALLED = "incident-service:18";
    private static final CountDownLatch RELEASE_STALLED = new CountDownLatch(1);
    private static final AtomicBoolean STALL_ONCE = new AtomicBoolean(true);
    private static final AtomicBoolean FAIL_ENGINEER = new AtomicBoolean(true);
    private static final CopyOnWriteArrayList<JsonNode> ACCEPTED = new CopyOnWriteArrayList<>();
    private static HttpServer mailbox;

    @Autowired JdbcClient jdbc;
    @Autowired EmbeddedKafkaBroker broker;

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) throws IOException {
        mailbox = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        mailbox.createContext("/api/v1/send", exchange -> {
            try (exchange) {
                var message = JSON.readTree(exchange.getRequestBody());
                boolean engineer = message.path("To").get(0).path("Email").asText().equals("engineer@example.test");
                if (message.path("Text").asText().contains(STALLED) && STALL_ONCE.getAndSet(false)) {
                    exchange.sendResponseHeaders(200, 0);
                    exchange.getResponseBody().write('x');
                    exchange.getResponseBody().flush();
                    try {
                        RELEASE_STALLED.await(15, TimeUnit.SECONDS);
                    } catch (InterruptedException interrupted) {
                        Thread.currentThread().interrupt();
                    }
                } else if (engineer && FAIL_ENGINEER.getAndSet(false)) {
                    exchange.sendResponseHeaders(503, -1);
                } else {
                    ACCEPTED.add(message);
                    exchange.sendResponseHeaders(200, -1);
                }
            }
        });
        mailbox.start();
        registry.add("notifications.mailpit-port", () -> mailbox.getAddress().getPort());
        registry.add("spring.datasource.url", () -> System.getenv("NOTIFICATIONS_TEST_DB_URL"));
        registry.add("notifications.engineer", () -> "engineer@example.test");
        registry.add("notifications.commander", () -> "commander@example.test");
    }

    @AfterAll
    static void closeMailbox() {
        if (mailbox != null) {
            mailbox.stop(0);
        }
    }

    @Test
    void routesBothEventTypesRetriesAndDeduplicates() throws Exception {
        assertThat(jdbc.sql("SELECT COUNT(*) FROM notification").query(Integer.class).single()).isZero();
        String instant = "2026-12-20T00:00:00.123456789Z";
        var alert = Map.of("eventId", ALERT, "eventType", "ALERT_FIRING", "occurredAt", instant,
                "fingerprint", "fedcba9876543210", "startsAt", instant);
        var commander = Map.of("eventId", COMMANDER, "eventType", "COMMANDER_RECOMMENDATION_APPROVED",
                "occurredAt", instant, "incidentId", "e055dee5-3d9f-4e9e-a711-eb50c9a40fcd");

        try (var producer = new KafkaProducer<>(
                KafkaTestUtils.producerProps(broker), new StringSerializer(), new StringSerializer())) {
            publish(producer, "alert-service:41", alert);
            publish(producer, ALERT, alert);
            publish(producer, ALERT, alert);
            publish(producer, COMMANDER, commander);
            publish(producer, COMMANDER, commander);
        }

        await().atMost(Duration.ofSeconds(25)).untilAsserted(() -> {
            assertThat(attempts(ALERT)).containsExactly("RETRY");
            assertThat(attempts(COMMANDER)).containsExactly("DELIVERED");
        });
        assertThat(jdbc.sql("""
                SELECT http_status FROM notification_attempt WHERE event_id = ? AND attempt_no = 1
                """).param(ALERT).query(Integer.class).single()).isEqualTo(503);
        assertThat(jdbc.sql("SELECT COUNT(*) FROM notification").query(Integer.class).single()).isEqualTo(2);
        jdbc.sql("UPDATE notification SET next_attempt_at = UTC_TIMESTAMP(6) WHERE event_id = ?")
                .param(ALERT).update();

        await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                assertThat(attempts(ALERT)).containsExactly("RETRY", "DELIVERED"));
        assertThat(ACCEPTED).hasSize(2);
        assertThat(ACCEPTED).anySatisfy(message -> {
            assertThat(message.path("To").get(0).path("Email").asText()).isEqualTo("engineer@example.test");
            assertThat(message.path("Text").asText()).contains(ALERT, "fedcba9876543210");
        }).anySatisfy(message -> {
            assertThat(message.path("To").get(0).path("Email").asText()).isEqualTo("commander@example.test");
            assertThat(message.path("Text").asText()).contains(COMMANDER, commander.get("incidentId"));
        });
        try (var producer = new KafkaProducer<>(
                KafkaTestUtils.producerProps(broker), new StringSerializer(), new StringSerializer())) {
            publish(producer, STALLED, Map.of("eventId", STALLED, "eventType", "COMMANDER_RECOMMENDATION_APPROVED",
                    "occurredAt", instant, "incidentId", commander.get("incidentId")));
            try {
                await().atMost(Duration.ofSeconds(12)).untilAsserted(() ->
                        assertThat(attempts(STALLED)).containsExactly("RETRY"));
            } finally {
                RELEASE_STALLED.countDown();
            }
            jdbc.sql("UPDATE notification SET next_attempt_at = UTC_TIMESTAMP(6) WHERE event_id = ?")
                    .param(STALLED).update();
            await().atMost(Duration.ofSeconds(10)).untilAsserted(() ->
                    assertThat(attempts(STALLED)).containsExactly("RETRY", "DELIVERED"));
        }
    }

    private void publish(KafkaProducer<String, String> producer, String key, Map<String, String> event) throws Exception {
        producer.send(new ProducerRecord<>(TOPIC, key, JSON.writeValueAsString(event))).get(10, TimeUnit.SECONDS);
    }

    private List<String> attempts(String id) {
        return jdbc.sql("SELECT status FROM notification_attempt WHERE event_id = ? ORDER BY attempt_no")
                .param(id).query(String.class).list();
    }
}
