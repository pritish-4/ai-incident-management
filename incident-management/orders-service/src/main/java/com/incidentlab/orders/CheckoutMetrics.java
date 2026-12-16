package com.incidentlab.orders;

import com.incidentlab.orders.CheckoutOrder.Step;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Locale;
import java.util.Map;
import java.util.function.ToDoubleFunction;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

@Component
class CheckoutMetrics {
    private static final long MAX_SAMPLE_AGE = Duration.ofSeconds(15).toNanos();

    private final OrderRepository orders;
    private final Map<Step, Counter> retries = new EnumMap<>(Step.class);
    private final Map<Step, Timer> durations = new EnumMap<>(Step.class);
    private volatile Sample pending;

    CheckoutMetrics(OrderRepository orders, MeterRegistry registry) {
        this.orders = orders;
        for (Step step : Step.values()) {
            String label = step.name().toLowerCase(Locale.ROOT);
            if (step.finished()) {
                durations.put(step, Timer.builder("checkout.orders.duration")
                        .description("Time from order acceptance to a terminal checkout outcome")
                        .tag("outcome", label)
                        .serviceLevelObjectives(Duration.ofSeconds(1), Duration.ofSeconds(5),
                                Duration.ofSeconds(15), Duration.ofSeconds(30), Duration.ofMinutes(1))
                        .register(registry));
            } else {
                retries.put(step, Counter.builder("checkout.orders.retries")
                        .description("Checkout steps rescheduled for retry")
                        .tag("step", label)
                        .register(registry));
            }
        }
        Gauge.builder("checkout.orders.pending", this, metrics -> metrics.pendingValue(OrderRepository.PendingOrders::count))
                .description("Orders with a checkout step still pending").register(registry);
        Gauge.builder("checkout.orders.pending.oldest", this,
                        metrics -> metrics.pendingValue(OrderRepository.PendingOrders::oldestSeconds))
                .baseUnit("seconds").description("Age of the oldest pending checkout").register(registry);
    }

    @Scheduled(fixedDelay = 5000)
    void samplePending() {
        try {
            pending = new Sample(orders.pendingOrders(), System.nanoTime());
        } catch (DataAccessException unavailable) {
            pending = null;
        }
    }

    void retried(Step step) {
        retries.get(step).increment();
    }

    void finished(CheckoutOrder order, Step outcome) {
        if (order.createdAt() == null) {
            return;
        }
        Duration duration = Duration.between(order.createdAt(), Instant.now());
        durations.get(outcome).record(duration.isNegative() ? Duration.ZERO : duration);
    }

    private double pendingValue(ToDoubleFunction<OrderRepository.PendingOrders> value) {
        Sample sample = pending;
        if (sample == null || System.nanoTime() - sample.measuredAt() > MAX_SAMPLE_AGE) {
            return Double.NaN;
        }
        return value.applyAsDouble(sample.orders());
    }

    private record Sample(OrderRepository.PendingOrders orders, long measuredAt) {}
}
