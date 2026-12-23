package io.github.todosievnikolay.signalferry.message;

import com.fasterxml.jackson.annotation.JsonRawValue;
import org.jspecify.annotations.Nullable;

/**
 * What a tenant tells its customers about one kind of event.
 *
 * @param example JSON such as the payload of a message; null if there is none
 */
public record EventType(String name, String description, @JsonRawValue @Nullable String example) {
}
