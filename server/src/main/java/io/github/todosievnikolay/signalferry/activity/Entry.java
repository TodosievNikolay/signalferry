package io.github.todosievnikolay.signalferry.activity;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * One line of the log.
 *
 * @param consumer the key of the consumer that it was about, which may not exist any more
 * @param detail   what exactly has changed, in words; often empty
 */
public record Entry(UUID id, Instant at, Actor by, Action action, @Nullable String consumer, Subject subject,
        String detail) {

    /**
     * What was changed.
     *
     * @param id   the id of the endpoint, the key, the member and so on; null for things that have only a name
     * @param name as it was at that moment
     */
    public record Subject(@Nullable UUID id, String name) {
    }
}
