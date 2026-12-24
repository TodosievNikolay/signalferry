package io.github.todosievnikolay.signalferry.message;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** The body format recommended by Standard Webhooks, and one more field for tests. */
public final class Envelope {

    private Envelope() {
    }

    public static ObjectNode of(JsonMapper json, String eventType, Instant time, JsonNode payload) {
        return of(json, eventType, time, false, payload);
    }

    /**
     * @param test a test looks like a real event, so it says what it is. This is in the body and not in a header, because
     *             the signature covers only the body: nobody can declare a real event to be a test.
     */
    public static ObjectNode of(JsonMapper json, String eventType, Instant time, boolean test, JsonNode payload) {
        ObjectNode envelope = json.createObjectNode();
        envelope.put("type", eventType);
        envelope.put("timestamp", time.truncatedTo(ChronoUnit.MILLIS).toString());
        if (test) {
            envelope.put("test", true);
        }
        envelope.set("data", payload);
        return envelope;
    }
}
