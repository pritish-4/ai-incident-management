package com.incidentlab.notifications;

import com.fasterxml.jackson.databind.ObjectMapper;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.net.ProxySelector;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class MailpitDelivery {
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(3))
            .proxy(ProxySelector.of(null)).followRedirects(HttpClient.Redirect.NEVER).build();
    private final NotificationRepository repository;
    private final ObjectMapper json;
    private final URI endpoint;

    MailpitDelivery(NotificationRepository repository, ObjectMapper json,
                    @Value("${notifications.mailpit-port}") int port) {
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("Invalid local Mailpit port.");
        }
        this.repository = repository;
        this.json = json;
        this.endpoint = URI.create("http://127.0.0.1:" + port + "/api/v1/send");
    }

    @Scheduled(fixedDelay = 500)
    void deliver() {
        repository.claim().ifPresent(this::deliver);
    }

    private void deliver(NotificationRepository.Delivery delivery) {
        Integer status = null;
        try {
            NotificationEvent event = delivery.event();
            boolean alert = event.type() == NotificationEvent.Type.ALERT_FIRING;
            String subject = alert ? "New firing alert" : "Commander escalation approved";
            String detail = alert ? "Alert fingerprint " + event.reference() + " started at " + event.alertStart()
                    : "Incident " + event.reference() + " has an approved commander escalation.";
            String text = detail + "\nEvent " + event.id() + " recorded at " + event.occurredAt() + "\n";
            String body = json.writeValueAsString(Map.of("From", Map.of("Email", "incidents@example.test"),
                    "To", List.of(Map.of("Email", delivery.recipient())), "Subject", subject, "Text", text));
            var request = HttpRequest.newBuilder(endpoint).timeout(Duration.ofSeconds(5))
                    .header("Content-Type", "application/json")
                    .POST(HttpRequest.BodyPublishers.ofString(body)).build();
            status = send(request);
        } catch (IOException | ExecutionException | TimeoutException ignored) {
            // Store a retry without persisting response or transport details.
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            return;
        }
        repository.finish(delivery, status);
    }

    private int send(HttpRequest request) throws InterruptedException, ExecutionException, TimeoutException {
        var response = http.sendAsync(request, HttpResponse.BodyHandlers.discarding());
        try {
            return response.get(5, TimeUnit.SECONDS).statusCode();
        } finally {
            if (!response.isDone()) {
                response.cancel(true);
            }
        }
    }

    @PreDestroy
    void close() {
        http.shutdownNow();
    }
}
