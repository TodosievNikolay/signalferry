package io.github.todosievnikolay.signalferry.template;

import java.util.List;

/**
 * For example {@code {{ data.customer.name ?? 'a guest' }}}.
 *
 * @param choices the first one that the event has is used
 */
record Placeholder(List<Choice> choices) {

    sealed interface Choice permits Constant, EventPath {
    }

    /** A text that the template itself brings along. */
    record Constant(String text) implements Choice {
    }
}
