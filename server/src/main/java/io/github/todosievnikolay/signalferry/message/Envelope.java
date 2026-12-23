package io.github.todosievnikolay.signalferry.message;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/** The body format recommended by Standard Webhooks. */
public final class Envelope {

    private Envelope() {
    }

    public static ObjectNode of(JsonMapper json, String eventType, Instant time, JsonNode payload) {
        ObjectNode envelope = json.createObjectNode();
        envelope.put("type", eventType);
        envelope.put("timestamp", time.truncatedTo(ChronoUnit.MILLIS).toString());
        envelope.set("data", payload);
        return envelope;
    }
}
