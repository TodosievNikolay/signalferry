package io.github.todosievnikolay.signalferry.message;

import java.util.List;

/** Names such as {@code invoice.paid}: words of letters, digits, dashes and underscores, separated by dots. */
public final class EventTypes {

    private static final String WORDS = "[A-Za-z0-9_-]+(\\.[A-Za-z0-9_-]+)*";

    public static final String NAME_PATTERN = WORDS;
    /** A name, or a prefix followed by {@code .*}. */
    public static final String FILTER_PATTERN = WORDS + "(\\.\\*)?";
    public static final int MAX_LENGTH = 200;

    /**
     * Whether an endpoint gets an event. {@link MessageService} has the same rule in SQL.
     *
     * @param filters of the endpoint; none means every event
     */
    public static boolean matches(List<String> filters, String name) {
        return filters.isEmpty() || filters.stream().anyMatch(filter -> filter.equals(name)
                || filter.endsWith(".*") && name.startsWith(filter.substring(0, filter.length() - 1)));
    }

    private EventTypes() {
    }
}
