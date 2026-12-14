package com.incidentlab.orders;

import com.incidentlab.orders.CheckoutOrder.Details;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
class OrderService {
    private final OrderRepository orders;

    OrderService(OrderRepository orders) {
        this.orders = orders;
    }

    @Transactional
    public CheckoutOrder create(UUID requestKey, Details details) {
        orders.insertIfAbsent(UUID.randomUUID(), requestKey, details);
        CheckoutOrder current = orders.findByRequestKey(requestKey).orElseThrow();
        if (!current.details().equals(details)) {
            throw new RequestConflict();
        }
        return current;
    }

    CheckoutOrder get(UUID id) {
        return orders.find(id).orElseThrow(OrderNotFound::new);
    }

    static class RequestConflict extends RuntimeException {}
    static class OrderNotFound extends RuntimeException {}
}
