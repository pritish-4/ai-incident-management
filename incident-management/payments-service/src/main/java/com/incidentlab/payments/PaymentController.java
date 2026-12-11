package com.incidentlab.payments;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Positive;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.CacheControl;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.http.converter.HttpMessageNotReadableException;
import org.springframework.web.bind.MethodArgumentNotValidException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.context.request.async.DeferredResult;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
public class PaymentController {
    private static final long SIMULATED_TIMEOUT_MILLIS = 2_000;
    private final PaymentService payments;

    public PaymentController(PaymentService payments) {
        this.payments = payments;
    }

    @PutMapping("/payments/{attemptId}")
    DeferredResult<ResponseEntity<?>> authorize(@PathVariable UUID attemptId, @Valid @RequestBody Request request) {
        // The transaction has committed before the response is delayed.
        var authorization = payments.authorize(attemptId, request.amountMinor(), request.currency(), request.scenario());
        var result = new DeferredResult<ResponseEntity<?>>(SIMULATED_TIMEOUT_MILLIS);
        if (authorization.simulateTimeout()) {
            result.onTimeout(() -> result.setResult(problem(HttpStatus.GATEWAY_TIMEOUT,
                    "Payment response timed out. Look up or retry the same attempt ID.")));
        } else {
            result.setResult(payment(authorization.payment()));
        }
        return result;
    }

    @GetMapping("/payments/{attemptId}")
    ResponseEntity<PaymentService.Payment> get(@PathVariable UUID attemptId) {
        return payment(payments.get(attemptId));
    }

    @PutMapping("/payments/{attemptId}/void")
    ResponseEntity<PaymentService.Payment> voidAuthorization(@PathVariable UUID attemptId) {
        return payment(payments.voidAuthorization(attemptId));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentNotValidException.class,
            MethodArgumentTypeMismatchException.class})
    ResponseEntity<ProblemDetail> invalidRequest() {
        var detail = ProblemDetail.forStatusAndDetail(HttpStatus.BAD_REQUEST, "Invalid payment request.");
        detail.setInstance(URI.create("/payments"));
        return ResponseEntity.badRequest().cacheControl(CacheControl.noStore()).body(detail);
    }

    @ExceptionHandler(PaymentService.Conflict.class)
    ResponseEntity<ProblemDetail> conflict(PaymentService.Conflict exception) {
        return problem(HttpStatus.CONFLICT, exception.getMessage());
    }

    @ExceptionHandler(PaymentService.NotFound.class)
    ResponseEntity<ProblemDetail> notFound() {
        return problem(HttpStatus.NOT_FOUND, "No payment exists for this attempt ID.");
    }

    private ResponseEntity<PaymentService.Payment> payment(PaymentService.Payment payment) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(payment);
    }

    private ResponseEntity<ProblemDetail> problem(HttpStatus status, String detail) {
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore())
                .body(ProblemDetail.forStatusAndDetail(status, detail));
    }

    record Request(@NotNull @Positive Long amountMinor, @NotNull @Pattern(regexp = "[A-Z]{3}") String currency,
                   @NotNull PaymentService.Scenario scenario) {}
}
