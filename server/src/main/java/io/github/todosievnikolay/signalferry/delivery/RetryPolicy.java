package io.github.todosievnikolay.signalferry.delivery;

import io.github.todosievnikolay.signalferry.config.SignalFerryProperties;
import java.time.Duration;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.DoubleSupplier;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** Says how long to wait after a failed attempt, or that it was the last one. */
@Component
class RetryPolicy {

    private final List<Duration> delays;
    private final double jitter;
    private final Duration maxRetryAfter;
    private final DoubleSupplier random;

    @Autowired
    RetryPolicy(SignalFerryProperties properties) {
        this(properties.retry(), () -> ThreadLocalRandom.current().nextDouble());
    }

    /** @param random returns values from 0 (inclusive) to 1 (exclusive) */
    RetryPolicy(SignalFerryProperties.Retry retry, DoubleSupplier random) {
        this.delays = List.copyOf(retry.delays());
        this.jitter = retry.jitter();
        this.maxRetryAfter = retry.maxRetryAfter();
        this.random = random;
    }

    /**
     * @param attempts attempts made so far, at least 1
     * @return empty if the delivery has failed for good
     */
    Optional<Duration> nextDelay(int attempts, @Nullable Duration retryAfter) {
        if (attempts > delays.size()) {
            return Optional.empty();
        }
        // Jitter spreads the retries out. Without it everything that failed together would come back together.
        double factor = 1 + jitter * (2 * random.getAsDouble() - 1);
        Duration delay = Duration.ofMillis(Math.round(delays.get(attempts - 1).toMillis() * factor));
        Duration requested = cappedRetryAfter(retryAfter);
        return Optional.of(delay.compareTo(requested) >= 0 ? delay : requested);
    }

    /** The receiver may ask for a break, but not for an endless one. */
    Duration cappedRetryAfter(@Nullable Duration retryAfter) {
        if (retryAfter == null || retryAfter.isNegative()) {
            return Duration.ZERO;
        }
        return retryAfter.compareTo(maxRetryAfter) > 0 ? maxRetryAfter : retryAfter;
    }
}
