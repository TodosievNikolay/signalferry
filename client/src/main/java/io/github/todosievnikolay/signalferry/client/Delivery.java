package io.github.todosievnikolay.signalferry.client;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/**
 * One message on its way to one endpoint.
 *
 * @param orderingKey    see {@link Message#withOrderingKey}, or null
 * @param nextAttemptAt  null when the delivery is finished, or while an earlier one with the same ordering key is not
 * @param lastStatusCode null if the receiver has not answered
 * @param lastError      null if there was no error
 * @param completedAt    null until the delivery is finished
 */
public record Delivery(UUID id, UUID messageId, UUID endpointId, String eventType, String orderingKey, Status status,
        int attempts, Instant nextAttemptAt, Integer lastStatusCode, String lastError, Instant createdAt, Instant completedAt) {

    public enum Status {
        PENDING, SUCCEEDED, FAILED,
        /** The server is newer than this library and knows more. */
        UNKNOWN
    }

    /**
     * @param outcome         for example {@code DELIVERED}, {@code REJECTED} or {@code TIMEOUT}
     * @param statusCode      null if the receiver has not answered
     * @param responseSnippet the start of the answer, or null
     */
    public record Attempt(int number, String outcome, Integer statusCode, String error, String responseSnippet,
            int durationMs, Instant startedAt) {
    }

    /** A delivery with everything that has been tried so far. */
    public record Details(Delivery delivery, List<Attempt> attempts) {
    }

    /** Which deliveries to list. The conditions can be combined. */
    public record Filter(UUID messageId, UUID endpointId, Status status) {

        public static Filter all() {
            return new Filter(null, null, null);
        }

        public Filter message(UUID messageId) {
            return new Filter(messageId, endpointId, status);
        }

        public Filter endpoint(UUID endpointId) {
            return new Filter(messageId, endpointId, status);
        }

        public Filter status(Status status) {
            return new Filter(messageId, endpointId, status);
        }
    }

    static Delivery read(Json.Fields fields) {
        return new Delivery(fields.id("id"), fields.id("messageId"), fields.id("endpointId"), fields.text("eventType"),
                fields.text("orderingKey"), fields.oneOf("status", Status.class, Status.UNKNOWN), fields.number("attempts"),
                fields.time("nextAttemptAt"), fields.number("lastStatusCode"), fields.text("lastError"),
                fields.time("createdAt"), fields.time("completedAt"));
    }

    static Attempt readAttempt(Json.Fields fields) {
        return new Attempt(fields.number("number"), fields.text("outcome"), fields.number("statusCode"),
                fields.text("error"), fields.text("responseSnippet"), fields.number("durationMs"),
                fields.time("startedAt"));
    }
}
