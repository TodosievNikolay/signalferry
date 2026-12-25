package io.github.todosievnikolay.signalferry.message;

import com.fasterxml.jackson.annotation.JsonRawValue;
import io.swagger.v3.oas.annotations.media.Schema;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * An event that you have sent.
 *
 * @param body           the exact JSON that receivers get
 * @param orderingKey    null if the order does not matter
 * @param idempotencyKey null if you have sent none
 */
public record Message(UUID id, String eventType, @Schema(types = "object") @JsonRawValue String body, @Nullable String orderingKey,
        @Nullable String idempotencyKey,
        Instant createdAt) {
}
