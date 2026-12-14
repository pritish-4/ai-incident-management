package com.incidentlab.inventory;

import com.incidentlab.inventory.Reservation.Status;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ReservationService {
    private final ReservationRepository repository;

    public ReservationService(ReservationRepository repository) {
        this.repository = repository;
    }

    @Transactional
    public Reservation reserve(UUID orderId, UUID productId, int quantity) {
        repository.insertPendingIfAbsent(orderId, productId, quantity);

        Reservation current = repository.findForUpdate(orderId).orElseThrow(ReservationNotFoundException::new);

        if (!current.productId().equals(productId) || current.quantity() != quantity) {
            throw new ReservationConflictException("This order ID already has a reservation request with different details.");
        }
        if (current.status() != Status.PENDING) {
            return current;
        }

        boolean deducted = repository.deductStockIfAvailable(productId, quantity);

        return setStatus(current, deducted ? Status.RESERVED : Status.REJECTED);
    }

    public Reservation get(UUID orderId) {
        return repository.find(orderId).orElseThrow(ReservationNotFoundException::new);
    }

    @Transactional
    public Reservation commit(UUID orderId) {
        return finish(orderId, Status.COMMITTED);
    }

    @Transactional
    public Reservation release(UUID orderId) {
        return finish(orderId, Status.RELEASED);
    }

    private Reservation finish(UUID orderId, Status target) {
        Reservation current = repository.findForUpdate(orderId).orElseThrow(ReservationNotFoundException::new);
        if (current.status() == target) {
            return current;
        }
        if (current.status() != Status.RESERVED) {
            throw new ReservationConflictException(
                    "Cannot change a reservation from " + current.status() + " to " + target + ".");
        }
        if (target == Status.RELEASED) {
            // The reservation lock prevents a second release from restoring stock again.
            if (!repository.restoreStock(current.productId(), current.quantity())) {
                throw new IllegalStateException("Stock row for reserved product is missing.");
            }
        }
        return setStatus(current, target);
    }

    private Reservation setStatus(Reservation current, Status status) {
        repository.updateStatus(current.orderId(), status);
        return new Reservation(current.orderId(), current.productId(), current.quantity(), status);
    }

    static class ReservationConflictException extends RuntimeException {
        ReservationConflictException(String message) {
            super(message);
        }
    }

    static class ReservationNotFoundException extends RuntimeException {}
}
