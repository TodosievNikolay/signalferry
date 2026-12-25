package io.github.todosievnikolay.signalferry.consumer;

import com.fasterxml.jackson.annotation.JsonIgnore;
import java.time.Instant;
import java.util.UUID;

/**
 * A customer of yours who receives webhooks.
 *
 * @param key your own id of this customer
 */
public record Consumer(@JsonIgnore UUID id, String key, String name, Instant createdAt) {

    public static final String KEY_PATTERN = "[A-Za-z0-9][A-Za-z0-9._-]{0,99}";
}
