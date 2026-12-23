package io.github.todosievnikolay.signalferry.client;

import java.time.Instant;

/**
 * One of your customers.
 *
 * @param key your own id of this customer
 */
public record Consumer(String key, String name, Instant createdAt) {

    static Consumer read(Json.Fields fields) {
        return new Consumer(fields.text("key"), fields.text("name"), fields.time("createdAt"));
    }
}
