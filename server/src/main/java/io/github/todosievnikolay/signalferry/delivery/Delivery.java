package io.github.todosievnikolay.signalferry.delivery;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * One message on its way to one endpoint.
 *
 * @param status         PENDING: there are attempts left; SUCCEEDED: the receiver has accepted it; FAILED: given up
 * @param blocked        an earlier delivery with the same ordering key has to be finished first
 * @param attempts       how many there were until now
 * @param nextAttemptAt  null when the delivery is finished or blocked
 * @param lastStatusCode what the receiver has answered last; null if there was no answer
 * @param lastError      what went wrong last, in words
 * @param completedAt    null while there are attempts left
 */
public record Delivery(UUID id, UUID messageId, UUID endpointId, String eventType, @Nullable String orderingKey,
        Status status, boolean blocked, int attempts,
        @Nullable Instant nextAttemptAt, @Nullable Integer lastStatusCode, @Nullable String lastError,
        Instant createdAt, @Nullable Instant completedAt) {

    public enum Status {
        PENDING, SUCCEEDED, FAILED
    }

    /**
     * One request to the receiver.
     *
     * @param number          counted from 1
     * @param outcome         DELIVERED: the answer was 2xx; REJECTED: it was something else; for the others there was none
     * @param statusCode      null if there was no answer
     * @param error           what went wrong, in words
     * @param responseSnippet the start of the answer
     */
    public record Attempt(int number, Outcome outcome, @Nullable Integer statusCode, @Nullable String error,
            @Nullable String responseSnippet, int durationMs, Instant startedAt) {
    }

    /** @param attempts the first one comes first */
    public record Details(Delivery delivery, List<Attempt> attempts) {
    }
}
