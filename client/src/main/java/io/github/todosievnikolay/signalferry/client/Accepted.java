package io.github.todosievnikolay.signalferry.client;

import java.util.UUID;

/**
 * The message is stored and will be delivered.
 *
 * @param id         receivers get it as {@code webhook-id}
 * @param deliveries the number of endpoints that get the message; 0 if nobody has subscribed to this event type
 * @param replayed   true if a message with this idempotency key was accepted before and nothing new was stored
 */
public record Accepted(UUID id, int deliveries, boolean replayed) {
}
