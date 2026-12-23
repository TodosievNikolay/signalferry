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

    private Message(String eventType, String payload, String idempotencyKey) {
        this.eventType = eventType;
        this.payload = payload;
        this.idempotencyKey = idempotencyKey;
    }

    /**
     * @param eventType for example {@code order.created}
     * @param payload   any JSON text, written by the JSON library of your choice
     * @throws IllegalArgumentException if the payload is not JSON
     */
    public static Message of(String eventType, String payload) {
        Objects.requireNonNull(eventType, "eventType");
        Objects.requireNonNull(payload, "payload");
        try {
            Json.parse(payload);
        } catch (Json.SyntaxException e) {
            throw new IllegalArgumentException("the payload is not JSON: " + e.getMessage());
        }
        return new Message(eventType, payload, UUID.randomUUID().toString());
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
        return new Message(eventType, payload, idempotencyKey);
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

    /** Without the payload, which may contain personal data and does not belong into a log. */
    @Override
    public String toString() {
        return "Message[" + eventType + ", key " + idempotencyKey + "]";
    }
}
