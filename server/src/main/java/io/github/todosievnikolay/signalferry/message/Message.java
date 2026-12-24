package io.github.todosievnikolay.signalferry.message;

import com.fasterxml.jackson.annotation.JsonRawValue;
import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** @param body the exact JSON text that receivers get */
public record Message(UUID id, String eventType, @JsonRawValue String body, @Nullable String orderingKey,
        @Nullable String idempotencyKey,
        Instant createdAt) {
}
