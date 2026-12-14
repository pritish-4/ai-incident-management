package com.incidentlab.inventory;

import java.util.UUID;

public record Reservation(UUID orderId, UUID productId, int quantity, Status status) {
    public enum Status { PENDING, RESERVED, REJECTED, COMMITTED, RELEASED }
}
