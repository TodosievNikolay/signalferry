package io.github.todosievnikolay.signalferry.message;

/** Names such as {@code invoice.paid}: words of letters, digits, dashes and underscores, separated by dots. */
public final class EventTypes {

    private static final String WORDS = "[A-Za-z0-9_-]+(\\.[A-Za-z0-9_-]+)*";

    public static final String NAME_PATTERN = WORDS;
    /** A name, or a prefix followed by {@code .*}. */
    public static final String FILTER_PATTERN = WORDS + "(\\.\\*)?";
    public static final int MAX_LENGTH = 200;

    private EventTypes() {
    }
}
