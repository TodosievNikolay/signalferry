package io.github.todosievnikolay.signalferry.delivery;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Measured in the background, so that reading the metrics never waits for the database. */
@Component
class BacklogMetrics {

    private final DeliveryQueue queue;
    private volatile DeliveryQueue.Backlog last = new DeliveryQueue.Backlog(0, 0);

    BacklogMetrics(DeliveryQueue queue, MeterRegistry metrics) {
        this.queue = queue;
        Gauge.builder("signalferry.queue.due", () -> last.due())
                .description("deliveries that could be sent right now").register(metrics);
        Gauge.builder("signalferry.queue.oldest.age", () -> last.oldestAgeSeconds()).baseUnit("seconds")
                .description("waiting time of the oldest due delivery").register(metrics);
    }

    @Scheduled(fixedDelayString = "15s")
    void refresh() {
        last = queue.backlog();
    }
}
