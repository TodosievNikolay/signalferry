package io.github.todosievnikolay.signalferry.tenant;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/** @param prefix the first characters of the key, enough to recognise it in a list */
public record ApiKey(UUID id, String name, String prefix, Instant createdAt, @Nullable Instant revokedAt) {
}
