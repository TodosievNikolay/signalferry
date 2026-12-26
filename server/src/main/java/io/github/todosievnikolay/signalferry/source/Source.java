package io.github.todosievnikolay.signalferry.source;

import java.time.Instant;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * An address where somebody else sends events for a consumer.
 *
 * @param name           what the names of its events begin with: {@code github} makes {@code github.push}
 * @param url            what you enter at the sender; with the sender OTHER, put the secret in the place of {@code {secret}}
 * @param hasSecret      false: everything is refused until you set the secret that the sender shows
 * @param lastReceivedAt exact to about a minute
 * @param lastRefusal    why the last request was turned away; null if there was none
 */
public record Source(UUID id, String name, Sender sender, String url, boolean hasSecret, Instant createdAt,
        @Nullable Instant lastReceivedAt, @Nullable Refusal lastRefusal) {

    static final String NAME_PATTERN = "[A-Za-z0-9_-]{1,50}";

    /** A request that was not accepted. */
    public record Refusal(Instant at, String reason) {
    }

    /** Whether nothing was accepted since the last refusal. */
    public boolean refusing() {
        return lastRefusal != null && (lastReceivedAt == null || lastRefusal.at().isAfter(lastReceivedAt));
    }
}
