package com.incidentlab.inventory;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class ReservationController {
    private final ReservationService reservations;

    public ReservationController(ReservationService reservations) {
        this.reservations = reservations;
    }

    @PutMapping("/reservations/{orderId}")
    ResponseEntity<ReservationService.Reservation> reserve(
            @PathVariable UUID orderId, @Valid @RequestBody Request request) {
        var reservation = reservations.reserve(orderId, request.productId(), request.quantity());
        HttpStatus status = switch (reservation.status()) {
            case RESERVED, COMMITTED -> HttpStatus.OK;
            case PENDING, REJECTED, RELEASED -> HttpStatus.CONFLICT;
        };
        return ResponseEntity.status(status).body(reservation);
    }

    @GetMapping("/reservations/{orderId}")
    ResponseEntity<ReservationService.Reservation> get(@PathVariable UUID orderId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(reservations.get(orderId));
    }

    @PutMapping("/reservations/{orderId}/commit")
    ReservationService.Reservation commit(@PathVariable UUID orderId) {
        return reservations.commit(orderId);
    }

    @PutMapping("/reservations/{orderId}/release")
    ReservationService.Reservation release(@PathVariable UUID orderId) {
        return reservations.release(orderId);
    }

    @ExceptionHandler(ReservationService.ReservationConflictException.class)
    ProblemDetail reservationConflict(ReservationService.ReservationConflictException exception) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, exception.getMessage());
    }

    @ExceptionHandler(ReservationService.ReservationNotFoundException.class)
    ResponseEntity<ProblemDetail> reservationNotFound() {
        var detail = ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, "No reservation exists for this order ID.");
        return ResponseEntity.status(HttpStatus.NOT_FOUND).cacheControl(CacheControl.noStore()).body(detail);
    }

    record Request(@NotNull UUID productId, @NotNull @Positive Integer quantity) {}
}
