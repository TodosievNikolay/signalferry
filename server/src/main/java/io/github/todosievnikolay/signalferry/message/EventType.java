package io.github.todosievnikolay.signalferry.message;

import com.fasterxml.jackson.annotation.JsonRawValue;
import io.swagger.v3.oas.annotations.media.Schema;
import org.jspecify.annotations.Nullable;

/**
 * What you tell your customers about one kind of event.
 *
 * @param example JSON such as the payload of a message; null if there is none
 */
public record EventType(String name, String description, @Schema(types = "object") @JsonRawValue @Nullable String example) {
}
