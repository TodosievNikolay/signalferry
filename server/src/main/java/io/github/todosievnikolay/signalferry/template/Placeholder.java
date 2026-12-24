package io.github.todosievnikolay.signalferry.template;

import java.util.List;

/**
 * For example {@code {{ data.customer.name ?? 'a guest' }}}.
 *
 * @param choices the first one that the event has is used
 */
record Placeholder(List<Choice> choices) {

    sealed interface Choice {
    }

    /** A text that the template itself brings along. */
    record Constant(String text) implements Choice {
    }

    /** @param source as it was typed, for messages */
    record Path(String source, List<Step> steps) implements Choice {
    }

    /**
     * One name between the dots.
     *
     * @param index the place in a list, or -1 if the name is no number
     * @param every all elements of a list
     */
    record Step(String name, int index, boolean every) {

        static final Step EVERY = new Step("*", -1, true);

        static Step to(String name) {
            return new Step(name, name.matches("0|[1-9][0-9]{0,8}") ? Integer.parseInt(name) : -1, false);
        }
    }
}
