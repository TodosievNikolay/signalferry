package io.github.todosievnikolay.signalferry.endpoint;

import com.fasterxml.jackson.annotation.JsonRawValue;
import io.github.todosievnikolay.signalferry.condition.Condition;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * An address that webhooks go to.
 *
 * @param eventTypes   empty means every event; {@code invoice.*} means every event that starts with {@code invoice.}
 * @param conditions   all of them have to be true for the content of an event; empty if the content does not matter
 * @param template     JSON that says what the body looks like; null if events are sent as they are
 * @param headerNames  the headers that every request to it carries in addition; their values are secrets and never shown
 * @param status       PAUSED: switched off by you or your customer, new events wait; DISABLED: switched off by SignalFerry
 *                     because the receiver is gone, new events are not sent to it, not even later
 * @param statusReason why SignalFerry has switched it off
 */
public record Endpoint(UUID id, String url, String description, List<String> eventTypes, List<Condition> conditions,
        @Schema(types = "object") @JsonRawValue @Nullable String template, List<String> headerNames,
        EndpointStatus status, @Nullable String statusReason, Health health, Instant createdAt, Instant updatedAt) {

    /**
     * How the receiver has answered lately.
     *
     * @param consecutiveFailures 0 after every success
     * @param failingSince        null while it works
     * @param circuitOpenUntil    until then nothing is sent, to give the failing receiver a break
     */
    public record Health(int consecutiveFailures, @Nullable Instant failingSince, @Nullable Instant circuitOpenUntil) {
    }
}
