package com.incidentlab.orders;

import com.incidentlab.orders.CheckoutOrder.Details;
import com.incidentlab.orders.CheckoutOrder.Reason;
import com.incidentlab.orders.CheckoutOrder.Scenario;
import com.incidentlab.orders.CheckoutOrder.Step;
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
import org.springframework.web.bind.MissingRequestHeaderException;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.method.annotation.MethodArgumentTypeMismatchException;

@RestController
class OrderController {
    private final OrderService orders;

    OrderController(OrderService orders) {
        this.orders = orders;
    }

    @PostMapping("/orders")
    ResponseEntity<OrderView> create(@RequestHeader("Idempotency-Key") UUID key, @Valid @RequestBody Request request) {
        var details = new Details(request.productId(), request.quantity(), request.amountMinor(), request.currency(),
                request.scenario());
        var view = view(orders.create(key, details));
        return ResponseEntity.accepted().location(URI.create(view.statusUrl())).cacheControl(CacheControl.noStore())
                .body(view);
    }

    @GetMapping("/orders/{orderId}")
    ResponseEntity<OrderView> get(@PathVariable UUID orderId) {
        return ResponseEntity.ok().cacheControl(CacheControl.noStore()).body(view(orders.get(orderId)));
    }

    @ExceptionHandler({HttpMessageNotReadableException.class, MethodArgumentNotValidException.class,
            MethodArgumentTypeMismatchException.class, MissingRequestHeaderException.class})
    ResponseEntity<ProblemDetail> invalidRequest() {
        return problem(HttpStatus.BAD_REQUEST, "Invalid order request.");
    }

    @ExceptionHandler(OrderService.RequestConflict.class)
    ResponseEntity<ProblemDetail> conflict() {
        return problem(HttpStatus.CONFLICT, "This idempotency key already exists with different order details.");
    }

    @ExceptionHandler(OrderService.OrderNotFound.class)
    ResponseEntity<ProblemDetail> notFound() {
        return problem(HttpStatus.NOT_FOUND, "No order exists for this order ID.");
    }

    private OrderView view(CheckoutOrder order) {
        return new OrderView(order.id(), order.step().finished() ? order.step().name() : "PENDING",
                order.step(), order.reason(), "/orders/" + order.id());
    }

    private ResponseEntity<ProblemDetail> problem(HttpStatus status, String message) {
        var problem = ProblemDetail.forStatusAndDetail(status, message);
        problem.setInstance(URI.create("/orders"));
        return ResponseEntity.status(status).cacheControl(CacheControl.noStore()).body(problem);
    }

    record Request(@NotNull UUID productId, @NotNull @Positive Integer quantity,
                   @NotNull @Positive Long amountMinor, @NotNull @Pattern(regexp = "[A-Z]{3}") String currency,
                   @NotNull Scenario scenario) {}

    record OrderView(UUID orderId, String status, Step step, Reason reason, String statusUrl) {}
}
