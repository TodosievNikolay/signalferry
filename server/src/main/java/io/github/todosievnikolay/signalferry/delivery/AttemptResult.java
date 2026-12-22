package io.github.todosievnikolay.signalferry.delivery;

import java.time.Duration;
import java.time.Instant;
import org.jspecify.annotations.Nullable;

/** @param retryAfter the wish of the receiver from its Retry-After header */
record AttemptResult(Outcome outcome, @Nullable Integer statusCode, @Nullable String error,
        @Nullable String responseSnippet, @Nullable Duration retryAfter, Instant startedAt, Duration duration) {

    boolean delivered() {
        return outcome == Outcome.DELIVERED;
    }

    /** 410 means "do not send here any more". */
    boolean gone() {
        return statusCode != null && statusCode == 410;
    }
}
