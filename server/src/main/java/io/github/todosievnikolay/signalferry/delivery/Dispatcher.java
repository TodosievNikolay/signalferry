package io.github.todosievnikolay.signalferry.delivery;

import io.github.todosievnikolay.signalferry.config.SignalFerryProperties;
import io.github.todosievnikolay.signalferry.message.DeliveriesQueued;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.context.SmartLifecycle;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionalEventListener;

/**
 * One thread claims deliveries, a pool of threads sends them. The pool needs no limit of its own, because no more
 * than {@code max-in-flight} deliveries are claimed at a time.
 */
@Component
class Dispatcher implements SmartLifecycle {

    private static final Logger log = LoggerFactory.getLogger(Dispatcher.class);

    /** Lets several finished requests free their slots before the next claim, instead of one query for each. */
    private static final Duration CLAIM_PAUSE = Duration.ofMillis(5);
    private static final Duration ERROR_PAUSE = Duration.ofSeconds(1);

    private final DeliveryQueue queue;
    private final DeliveryWorker worker;
    private final SignalFerryProperties.Dispatcher settings;
    private final InFlight inFlight = new InFlight();
    /** Holds at most one signal: ten new messages need one look at the queue, not ten. */
    private final BlockingQueue<Boolean> signals = new ArrayBlockingQueue<>(1);

    private volatile boolean running;
    private @Nullable Thread loop;
    private @Nullable ExecutorService workers;

    Dispatcher(DeliveryQueue queue, DeliveryWorker worker, SignalFerryProperties properties, MeterRegistry metrics) {
        this.queue = queue;
        this.worker = worker;
        this.settings = properties.dispatcher();
        metrics.gauge("signalferry.inflight", inFlight, InFlight::total);
    }

    @TransactionalEventListener
    void onQueued(DeliveriesQueued event) {
        wakeUp();
    }

    void wakeUp() {
        signals.offer(true);
    }

    @Override
    public synchronized void start() {
        running = true;
        // platform threads on purpose, see "No virtual threads for now" in docs/ARCHITECTURE.md
        workers = Executors.newCachedThreadPool(Thread.ofPlatform().name("delivery-", 0).factory());
        loop = Thread.ofPlatform().name("dispatcher").start(this::run);
        log.info("Dispatcher started: up to {} requests at once, {} per tenant, {} per endpoint", settings.maxInFlight(),
                settings.maxInFlightPerTenant(), settings.maxInFlightPerEndpoint());
    }

    private void run() {
        while (running) {
            try {
                int free = settings.maxInFlight() - inFlight.total();
                List<ClaimedDelivery> claimed = free == 0 ? List.of()
                        : queue.claim(Math.min(free, settings.batchSize()), inFlight.perEndpoint());
                claimed.forEach(this::submit);
                if (claimed.isEmpty()) {
                    signals.poll(settings.pollInterval().toMillis(), TimeUnit.MILLISECONDS);
                }
                Thread.sleep(CLAIM_PAUSE);
            } catch (InterruptedException e) {
                return;
            } catch (RuntimeException e) {
                // most likely the database is away; the queue is still there when it comes back
                log.error("Cannot claim deliveries, trying again in {}", ERROR_PAUSE, e);
                pauseAfterError();
            }
        }
    }

    private void submit(ClaimedDelivery delivery) {
        inFlight.started(delivery.endpointId());
        workers.execute(() -> {
            try {
                worker.process(delivery);
            } catch (RuntimeException e) {
                // the result could not be saved; the lease ends and the delivery is sent again
                log.error("Cannot save the result of delivery {}", delivery.id(), e);
            } finally {
                inFlight.finished(delivery.endpointId());
                wakeUp();
            }
        });
    }

    private void pauseAfterError() {
        try {
            Thread.sleep(ERROR_PAUSE);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    /** Stops claiming, then gives running requests time to finish. Whatever is cut off returns after its lease. */
    @Override
    public synchronized void stop() {
        running = false;
        loop.interrupt();
        try {
            loop.join();
            workers.shutdown();
            if (!workers.awaitTermination(settings.shutdownGrace().toMillis(), TimeUnit.MILLISECONDS)) {
                log.warn("{} requests did not finish in time and will be sent again", inFlight.total());
                workers.shutdownNow();
            }
        } catch (InterruptedException e) {
            workers.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public boolean isAutoStartup() {
        return settings.enabled();
    }
}
