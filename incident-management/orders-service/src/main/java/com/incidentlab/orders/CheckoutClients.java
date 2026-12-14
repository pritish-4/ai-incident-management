package com.incidentlab.orders;

import com.incidentlab.orders.CheckoutOrder.Scenario;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

@Component
class CheckoutClients {
    private final RestClient inventory;
    private final RestClient payments;

    CheckoutClients(RestClient.Builder builder, @Value("${checkout.inventory-url}") String inventoryUrl,
                    @Value("${checkout.payments-url}") String paymentsUrl) {
        var client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(1)).build();
        var factory = new JdkClientHttpRequestFactory(client);
        factory.setReadTimeout(Duration.ofSeconds(1));
        inventory = builder.clone().baseUrl(inventoryUrl).requestFactory(factory).build();
        payments = builder.clone().baseUrl(paymentsUrl).requestFactory(factory).build();
    }

    InventoryStatus reserve(CheckoutOrder order) {
        var details = order.details();
        return inventoryChange(order, inventory.put().uri("/reservations/{id}", order.id())
                .body(new ReservationRequest(details.productId(), details.quantity())));
    }

    InventoryStatus commit(CheckoutOrder order) {
        return inventoryChange(order, inventory.put().uri("/reservations/{id}/commit", order.id()));
    }

    InventoryStatus release(CheckoutOrder order) {
        return inventoryChange(order, inventory.put().uri("/reservations/{id}/release", order.id()));
    }

    PaymentStatus authorize(CheckoutOrder order) {
        var details = order.details();
        return paymentStatus(order, payments.put().uri("/payments/{id}", order.id())
                .body(new AuthorizationRequest(details.amountMinor(), details.currency(), details.scenario())));
    }

    PaymentStatus voidAuthorization(CheckoutOrder order) {
        return paymentStatus(order, payments.put().uri("/payments/{id}/void", order.id()));
    }

    private InventoryStatus inventoryChange(CheckoutOrder order, RestClient.RequestHeadersSpec<?> request) {
        InventoryReply reply;
        try {
            reply = retrieve(request, InventoryReply.class);
        } catch (HttpClientErrorException.Conflict conflict) {
            // Lifecycle conflicts use ProblemDetail. Read the stored reservation before compensating.
            reply = retrieve(inventory.get().uri("/reservations/{id}", order.id()), InventoryReply.class);
        }
        var details = order.details();
        if (!order.id().equals(reply.orderId()) || !details.productId().equals(reply.productId())
                || details.quantity() != reply.quantity() || reply.status() == null) {
            throw new DependencyConflict();
        }
        return reply.status();
    }

    private PaymentStatus paymentStatus(CheckoutOrder order, RestClient.RequestHeadersSpec<?> request) {
        var reply = retrieve(request, PaymentReply.class);
        var details = order.details();
        if (!order.id().equals(reply.attemptId()) || details.amountMinor() != reply.amountMinor()
                || !details.currency().equals(reply.currency()) || details.scenario() != reply.scenario()
                || reply.status() == null) {
            throw new DependencyConflict();
        }
        return reply.status();
    }

    private <T> T retrieve(RestClient.RequestHeadersSpec<?> request, Class<T> type) {
        try {
            var response = request.retrieve().toEntity(type);
            if (!response.getStatusCode().is2xxSuccessful() || response.getBody() == null) {
                throw new DependencyConflict();
            }
            return response.getBody();
        } catch (HttpClientErrorException.Conflict conflict) {
            throw conflict;
        } catch (HttpClientErrorException failure) {
            int status = failure.getStatusCode().value();
            if (status == 408 || status == 429) {
                throw new RetryLater();
            }
            throw new DependencyConflict();
        } catch (RestClientException failure) {
            // Network errors and unsuccessful upstream responses may follow a committed operation.
            throw new RetryLater();
        }
    }

    record ReservationRequest(UUID productId, int quantity) {}
    record InventoryReply(UUID orderId, UUID productId, int quantity, InventoryStatus status) {}

    record AuthorizationRequest(long amountMinor, String currency, Scenario scenario) {}
    record PaymentReply(UUID attemptId, long amountMinor, String currency, Scenario scenario, PaymentStatus status) {}

    enum InventoryStatus { PENDING, RESERVED, REJECTED, COMMITTED, RELEASED }
    enum PaymentStatus { PENDING, AUTHORIZED, DECLINED, VOIDED }

    static class RetryLater extends RuntimeException {}
    static class DependencyConflict extends RuntimeException {}
}
