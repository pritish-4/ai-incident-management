package com.incidentlab.orders;

import com.incidentlab.orders.CheckoutClients.DependencyConflict;
import com.incidentlab.orders.CheckoutClients.PaymentStatus;
import com.incidentlab.orders.CheckoutClients.RetryLater;
import com.incidentlab.orders.CheckoutOrder.Reason;
import com.incidentlab.orders.CheckoutOrder.Step;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;

@Component
class CheckoutWorker {
    private final OrderRepository orders;
    private final CheckoutClients clients;
    private final CheckoutMetrics metrics;

    CheckoutWorker(OrderRepository orders, CheckoutClients clients, CheckoutMetrics metrics) {
        this.orders = orders;
        this.clients = clients;
        this.metrics = metrics;
    }

    @Scheduled(fixedDelayString = "${checkout.poll-delay:250}", initialDelayString = "${checkout.poll-delay:250}")
    void processDueOrders() {
        for (CheckoutOrder order : orders.due()) {
            if (orders.claim(order)) {
                process(order);
            }
        }
    }

    private void process(CheckoutOrder order) {
        Transition next;
        try {
            next = advance(order);
        } catch (RetryLater retry) {
            if (orders.completeClaim(order, order.step(), order.reason(), true)) {
                metrics.retried(order.step());
            }
            return;
        } catch (DependencyConflict | HttpClientErrorException.Conflict conflict) {
            next = new Transition(Step.NEEDS_ATTENTION, Reason.DEPENDENCY_CONFLICT);
        }
        // A reclaimed attempt may finish late. Only the current claim can move the order forward.
        if (orders.completeClaim(order, next.step(), next.reason(), false) && next.step().finished()) {
            metrics.finished(order, next.step());
        }
    }

    private Transition advance(CheckoutOrder order) {
        return switch (order.step()) {
            case RESERVE -> switch (clients.reserve(order)) {
                case RESERVED -> new Transition(Step.AUTHORIZE, null);
                case REJECTED -> new Transition(Step.CANCELLED, Reason.INVENTORY_UNAVAILABLE);
                case PENDING -> throw new RetryLater();
                case COMMITTED, RELEASED -> throw new DependencyConflict();
            };
            case AUTHORIZE -> switch (clients.authorize(order)) {
                case AUTHORIZED -> new Transition(Step.COMMIT, null);
                case DECLINED -> new Transition(Step.RELEASE, Reason.PAYMENT_DECLINED);
                case VOIDED -> new Transition(Step.RELEASE, Reason.PAYMENT_VOIDED);
                case PENDING -> throw new RetryLater();
            };
            case COMMIT -> switch (clients.commit(order)) {
                case COMMITTED -> new Transition(Step.CONFIRMED, null);
                case REJECTED, RELEASED -> new Transition(Step.VOID, Reason.INVENTORY_COMMIT_FAILED);
                case PENDING, RESERVED -> throw new RetryLater();
            };
            case RELEASE -> switch (clients.release(order)) {
                case RELEASED -> new Transition(Step.CANCELLED, order.reason());
                case PENDING, RESERVED -> throw new RetryLater();
                case COMMITTED, REJECTED -> throw new DependencyConflict();
            };
            case VOID -> {
                if (clients.voidAuthorization(order) != PaymentStatus.VOIDED) {
                    throw new DependencyConflict();
                }
                yield new Transition(Step.CANCELLED, order.reason());
            }
            case CONFIRMED, CANCELLED, NEEDS_ATTENTION -> throw new IllegalStateException("Terminal order was claimed.");
        };
    }

    private record Transition(Step step, Reason reason) {}
}

