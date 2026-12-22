package io.github.todosievnikolay.signalferry.endpoint;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** @param eventTypes empty means every event; {@code invoice.*} means every event that starts with {@code invoice.} */
public record Endpoint(UUID id, String url, String description, List<String> eventTypes, EndpointStatus status,
        @Nullable String statusReason, Health health, Instant createdAt, Instant updatedAt) {

    /** @param circuitOpenUntil until then nothing is sent, to give the failing receiver a break */
    public record Health(int consecutiveFailures, @Nullable Instant failingSince, @Nullable Instant circuitOpenUntil) {
    }
}
