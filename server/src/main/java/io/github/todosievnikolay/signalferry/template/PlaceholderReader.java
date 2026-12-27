package io.github.todosievnikolay.signalferry.template;

import java.util.ArrayList;
import java.util.List;

/** Finds the placeholders in one text of a template. */
final class PlaceholderReader {

    static final String OPEN = "{{";
    private static final String CLOSE = "}}";
    private static final String OR = "??";
    private static final List<String> ROOTS = List.of("data", "type", "timestamp", "id", "test");
    private static final int MAX_QUOTE = 60;

    private final String text;
    private int position;
    /** Where the current placeholder starts. */
    private int start;

    PlaceholderReader(String text) {
        this.text = text;
    }

    /** @return texts and placeholders in turn, without empty texts */
    List<Object> pieces() {
        List<Object> pieces = new ArrayList<>();
        while (position < text.length()) {
            start = text.indexOf(OPEN, position);
            if (start != position) {
                pieces.add(text.substring(position, start < 0 ? text.length() : start));
            }
            if (start < 0) {
                break;
            }
            position = start + OPEN.length();
            pieces.add(placeholder());
        }
        return pieces;
    }

    private Placeholder placeholder() {
        List<Placeholder.Choice> choices = new ArrayList<>();
        do {
            skipSpace();
            choices.add(at("'") ? new Placeholder.Constant(quoted()) : path());
            skipSpace();
        } while (take(OR));
        if (!take(CLOSE)) {
            throw wrong(position == text.length() ? "}} is missing at the end" : "after a value comes ?? or }}");
        }
        return new Placeholder(List.copyOf(choices));
    }

    /** For a text that is nothing but a path. */
    EventPath wholePath() {
        EventPath path = path();
        if (position < text.length()) {
            throw wrong("write names with a dot between them, and quotation marks around a name such as 'first name'");
        }
        return path;
    }

    private EventPath path() {
        int from = position;
        List<EventPath.Step> steps = new ArrayList<>();
        do {
            if (at("'")) {
                steps.add(EventPath.Step.to(quoted()));
            } else if (take("*")) {
                steps.add(EventPath.Step.EVERY);
            } else {
                steps.add(EventPath.Step.to(name()));
            }
        } while (take("."));
        if (!ROOTS.contains(steps.getFirst().name())) {
            throw wrong("a path starts with " + String.join(", ", ROOTS.subList(0, ROOTS.size() - 1)) + " or "
                    + ROOTS.getLast());
        }
        return new EventPath(text.substring(from, position), List.copyOf(steps));
    }

    private String name() {
        int from = position;
        while (position < text.length() && !Character.isWhitespace(text.charAt(position))
                && ".'?{}*|".indexOf(text.charAt(position)) < 0) {
            position++;
        }
        if (position == from) {
            throw wrong("a name is missing");
        }
        return text.substring(from, position);
    }

    /** A quotation mark inside is written twice. */
    private String quoted() {
        StringBuilder value = new StringBuilder();
        position++;
        while (true) {
            int end = text.indexOf('\'', position);
            if (end < 0) {
                throw wrong("a quotation mark ' is missing at the end");
            }
            value.append(text, position, end);
            position = end + 1;
            if (!at("'")) {
                return value.toString();
            }
            value.append('\'');
            position++;
        }
    }

    private boolean at(String symbol) {
        return text.startsWith(symbol, position);
    }

    private boolean take(String symbol) {
        if (!at(symbol)) {
            return false;
        }
        position += symbol.length();
        return true;
    }

    private void skipSpace() {
        while (position < text.length() && Character.isWhitespace(text.charAt(position))) {
            position++;
        }
    }

    private TemplateException wrong(String reason) {
        int close = text.indexOf(CLOSE, start);
        int end = close < 0 ? text.length() : close + CLOSE.length();
        String quote = end - start > MAX_QUOTE ? text.substring(start, start + MAX_QUOTE) + "…" : text.substring(start, end);
        return new TemplateException("\"" + quote + "\" is not understood: " + reason);
    }
}
