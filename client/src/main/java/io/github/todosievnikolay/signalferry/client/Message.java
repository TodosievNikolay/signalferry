package io.github.todosievnikolay.signalferry.client;

import java.util.Objects;
import java.util.UUID;
import java.util.regex.Pattern;

/** An event for one of your customers. */
public final class Message {

    // An HTTP header is no place for other characters. For example, java.net.http sends "é" and "ü" as "?", so two
    // different keys could become the same one.
    private static final Pattern KEY = Pattern.compile("[\\x21-\\x7E]{1,200}");

    private final String eventType;
    private final String payload;
    private final String idempotencyKey;
    private final String orderingKey;

    private Message(String eventType, String payload, String idempotencyKey, String orderingKey) {
        this.eventType = eventType;
        this.payload = payload;
        this.idempotencyKey = idempotencyKey;
        this.orderingKey = orderingKey;
    }

    /**
     * @param eventType for example {@code order.created}
     * @param payload   any JSON text, written by the JSON library of your choice
     * @throws IllegalArgumentException if the payload is not JSON
     */
    public static Message of(String eventType, String payload) {
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(payload, "payload");
        return new Message(eventType, Json.check(payload, "the payload"), UUID.randomUUID().toString(), null);
    }

    /**
     * Sets a key that belongs to the event, for example {@code order-17-created}. SignalFerry accepts a key once per
     * consumer and answers later calls with the first result.
     *
     * <p>Without this method the key is random. That protects against repetitions within one call, but not if your
     * application crashes and sends the event again after the restart.
     *
     * @param idempotencyKey 1 to 200 visible ASCII characters without spaces
     */
    public Message withKey(String idempotencyKey) {
        if (!KEY.matcher(idempotencyKey).matches()) {
            throw new IllegalArgumentException("an idempotency key has 1 to 200 visible ASCII characters without spaces");
        }
        return new Message(eventType, payload, idempotencyKey, orderingKey);
    }

    /**
     * Keeps events in order. Without this method they are sent at the same time and may overtake each other. An endpoint
     * gets a message only after it has accepted the previous one with the same key, or after all attempts have failed.
     *
     * <p>Use a key that is as small as possible, for example the number of the order and not of the customer: while one
     * message is repeated, the later ones with the same key wait.
     *
     * <p>The order is the one in which the server has stored the messages. So wait for {@link SignalFerryClient#send} to
     * return before you send the next message with the same key.
     *
     * @param orderingKey 1 to 200 characters
     */
    public Message withOrderingKey(String orderingKey) {
        if (orderingKey.isEmpty() || orderingKey.length() > 200) {
            throw new IllegalArgumentException("an ordering key has 1 to 200 characters");
        }
        return new Message(eventType, payload, idempotencyKey, orderingKey);
    }

    public String eventType() {
        return eventType;
    }

    public String payload() {
        return payload;
    }

    public String idempotencyKey() {
        return idempotencyKey;
    }

    /** @return null if the order does not matter */
    public String orderingKey() {
        return orderingKey;
    }

    /** Without the payload, which may contain personal data and does not belong into a log. */
    @Override
    public String toString() {
        return "Message[" + eventType + ", key " + idempotencyKey + "]";
    }
}
