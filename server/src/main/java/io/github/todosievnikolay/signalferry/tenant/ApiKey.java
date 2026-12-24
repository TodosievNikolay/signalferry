package io.github.todosievnikolay.signalferry.tenant;

import java.time.Instant;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * @param prefix     the first characters of the key, enough to recognise it in a list
 * @param rights     null: it may do everything
 * @param lastUsedAt exact to about a minute; null if it was not seen yet
 */
public record ApiKey(UUID id, String name, String prefix, @Nullable Set<KeyRight> rights, Instant createdAt,
        @Nullable Instant lastUsedAt, @Nullable Instant revokedAt) {
}
