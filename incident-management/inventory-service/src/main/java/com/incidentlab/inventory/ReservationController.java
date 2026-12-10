package com.incidentlab.inventory;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.ExceptionHandler;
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
        HttpStatus status = reservation.status() == ReservationService.Status.RESERVED
                ? HttpStatus.OK : HttpStatus.CONFLICT;
        return ResponseEntity.status(status).body(reservation);
    }

    @ExceptionHandler(ReservationService.ReservationConflictException.class)
    ProblemDetail reservationConflict() {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT,
                "This order ID already has a reservation request with different details.");
    }

    record Request(@NotNull UUID productId, @NotNull @Positive Integer quantity) {}
}
