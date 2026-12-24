package io.github.todosievnikolay.signalferry.delivery;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * @param blocked       an earlier delivery with the same ordering key has to be finished first
 * @param nextAttemptAt null when the delivery is finished or blocked
 */
public record Delivery(UUID id, UUID messageId, UUID endpointId, String eventType, @Nullable String orderingKey,
        Status status, boolean blocked, int attempts,
        @Nullable Instant nextAttemptAt, @Nullable Integer lastStatusCode, @Nullable String lastError,
        Instant createdAt, @Nullable Instant completedAt) {

    public enum Status {
        PENDING, SUCCEEDED, FAILED
    }

    public record Attempt(int number, Outcome outcome, @Nullable Integer statusCode, @Nullable String error,
            @Nullable String responseSnippet, int durationMs, Instant startedAt) {
    }

    public record Details(Delivery delivery, List<Attempt> attempts) {
    }
}
