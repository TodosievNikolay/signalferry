package io.github.todosievnikolay.signalferry.dashboard;

import io.github.todosievnikolay.signalferry.endpoint.EndpointStatus;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/** The status of an endpoint together with its health, as people see it. */
public enum EndpointState {

    WORKING("Active", Flag.GOOD),
    FAILING("Failing", Flag.WAITING),
    /** The circuit breaker is open. */
    RESTING("Resting", Flag.WAITING),
    PAUSED("Paused", Flag.OFF),
    DISABLED("Switched off", Flag.BAD);

    private final String label;
    private final Flag flag;

    EndpointState(String label, Flag flag) {
        this.label = label;
        this.flag = flag;
    }

    static EndpointState of(EndpointStatus status, int consecutiveFailures, @Nullable Instant circuitOpenUntil) {
        return switch (status) {
            case DISABLED -> DISABLED;
            case PAUSED -> PAUSED;
            case ACTIVE -> {
                if (circuitOpenUntil != null && circuitOpenUntil.isAfter(Instant.now())) {
                    yield RESTING;
                }
                yield consecutiveFailures > 0 ? FAILING : WORKING;
            }
        };
    }

    public String label() {
        return label;
    }

    public Flag flag() {
        return flag;
    }
}
