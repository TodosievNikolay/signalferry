package io.github.todosievnikolay.signalferry.client;

/**
 * What you tell your customers about one kind of event.
 *
 * @param name    for example {@code order.created}
 * @param example an invented payload as JSON text, or null
 */
public record EventType(String name, String description, String example) {

    static EventType read(Json.Fields fields) {
        return new EventType(fields.text("name"), fields.text("description"), fields.json("example"));
    }
}
