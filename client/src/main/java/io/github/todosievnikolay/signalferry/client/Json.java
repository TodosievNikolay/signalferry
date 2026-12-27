package io.github.todosievnikolay.signalferry.client;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Just enough JSON to talk to SignalFerry. A real JSON library would be a dependency, and its version would have to fit
 * the one of the application.
 */
final class Json {

    static final class SyntaxException extends RuntimeException {

        SyntaxException(String message) {
            super(message);
        }
    }

    /** Numbers stay text: a conversion could lose digits, and most of them are never looked at. */
    private record Number(String text) {
    }

    private static final Pattern NUMBER = Pattern.compile("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?");
    /** Deeper than the server accepts, but not so deep that the stack overflows. */
    private static final int MAX_DEPTH = 1000;

    private final String text;
    private int position;
    private int depth;

    private Json(String text) {
        this.text = text;
    }

    /** @return a Map, List, String, Number, Boolean or null */
    static Object parse(String text) {
        Json reader = new Json(text);
        reader.skipSpace();
        Object value = reader.value();
        if (reader.position < text.length()) {
            throw reader.unexpected();
        }
        return value;
    }

    /**
     * For text from the caller that becomes a part of a request.
     *
     * @throws IllegalArgumentException if it is not JSON
     */
    static String check(String text, String what) {
        try {
            parse(text);
            return text;
        } catch (SyntaxException e) {
            throw new IllegalArgumentException(what + " is not JSON: " + e.getMessage());
        }
    }

    /** The opposite of {@link #parse}. */
    private static String write(Object value) {
        if (value instanceof String text) {
            return quote(text);
        }
        if (value instanceof Number number) {
            return number.text();
        }
        if (value instanceof List<?> elements) {
            return elements.stream().map(Json::write).collect(Collectors.joining(",", "[", "]"));
        }
        if (value instanceof Map<?, ?> fields) {
            return fields.entrySet().stream().map(field -> quote((String) field.getKey()) + ":" + write(field.getValue()))
                    .collect(Collectors.joining(",", "{", "}"));
        }
        // true, false or null
        return String.valueOf(value);
    }

    /** Reads a value and the space behind it. */
    private Object value() {
        if (++depth > MAX_DEPTH) {
            throw new SyntaxException("more than " + MAX_DEPTH + " levels");
        }
        Object value = switch (peek()) {
            case '{' -> object();
            case '[' -> array();
            case '"' -> string();
            case 't' -> word("true", Boolean.TRUE);
            case 'f' -> word("false", Boolean.FALSE);
            case 'n' -> word("null", null);
            default -> number();
        };
        depth--;
        skipSpace();
        return value;
    }

    private Map<String, Object> object() {
        Map<String, Object> fields = new LinkedHashMap<>();
        next();
        skipSpace();
        if (accept('}')) {
            return fields;
        }
        do {
            skipSpace();
            if (peek() != '"') {
                throw unexpected();
            }
            String name = string();
            skipSpace();
            require(':');
            skipSpace();
            fields.put(name, value());
        } while (accept(','));
        require('}');
        return fields;
    }

    private List<Object> array() {
        List<Object> elements = new ArrayList<>();
        next();
        skipSpace();
        if (accept(']')) {
            return elements;
        }
        do {
            skipSpace();
            elements.add(value());
        } while (accept(','));
        require(']');
        return elements;
    }

    private String string() {
        StringBuilder result = new StringBuilder();
        next();
        while (true) {
            char c = next();
            if (c == '"') {
                return result.toString();
            }
            if (c < ' ') {
                position--;
                throw unexpected();
            }
            result.append(c == '\\' ? escaped() : c);
        }
    }

    private char escaped() {
        char c = next();
        return switch (c) {
            case '"', '\\', '/' -> c;
            case 'b' -> '\b';
            case 'f' -> '\f';
            case 'n' -> '\n';
            case 'r' -> '\r';
            case 't' -> '\t';
            case 'u' -> {
                int code = 0;
                for (int i = 0; i < 4; i++) {
                    char digit = next();
                    // Character.digit alone would also take the digits of other scripts
                    int value = digit < 128 ? Character.digit(digit, 16) : -1;
                    if (value < 0) {
                        position--;
                        throw unexpected();
                    }
                    code = code * 16 + value;
                }
                yield (char) code;
            }
            default -> {
                position--;
                throw unexpected();
            }
        };
    }

    private Number number() {
        Matcher matcher = NUMBER.matcher(text).region(position, text.length());
        if (!matcher.lookingAt()) {
            throw unexpected();
        }
        position = matcher.end();
        return new Number(matcher.group());
    }

    private Object word(String word, Object value) {
        if (!text.startsWith(word, position)) {
            throw unexpected();
        }
        position += word.length();
        return value;
    }

    private void skipSpace() {
        while (position < text.length() && " \t\n\r".indexOf(text.charAt(position)) >= 0) {
            position++;
        }
    }

    private char peek() {
        if (position == text.length()) {
            throw unexpected();
        }
        return text.charAt(position);
    }

    private char next() {
        char c = peek();
        position++;
        return c;
    }

    private boolean accept(char expected) {
        if (position < text.length() && text.charAt(position) == expected) {
            position++;
            return true;
        }
        return false;
    }

    private void require(char expected) {
        if (!accept(expected)) {
            throw unexpected();
        }
    }

    /** Names the position but not the text, which may be confidential. */
    private SyntaxException unexpected() {
        return new SyntaxException(position == text.length() ? "it ends too early"
                : "unexpected character at position " + position);
    }

    /** An object from an answer. A field that is missing is null, like in an answer of an older server. */
    record Fields(Map<?, ?> values) {

        static Fields of(String json) {
            return new Fields(cast(parse(json), Map.class));
        }

        String text(String name) {
            return cast(values.get(name), String.class);
        }

        UUID id(String name) {
            String text = text(name);
            return text == null ? null : UUID.fromString(text);
        }

        Instant time(String name) {
            String text = text(name);
            return text == null ? null : Instant.parse(text);
        }

        Integer number(String name) {
            Number number = cast(values.get(name), Number.class);
            return number == null ? null : Integer.valueOf(number.text());
        }

        <E extends Enum<E>> E oneOf(String name, Class<E> type, E unknown) {
            String text = text(name);
            for (E constant : type.getEnumConstants()) {
                if (constant.name().equals(text)) {
                    return constant;
                }
            }
            return unknown;
        }

        /** Any value as JSON text. */
        String json(String name) {
            Object value = values.get(name);
            return value == null ? null : write(value);
        }

        Fields object(String name) {
            return new Fields(cast(values.get(name), Map.class));
        }

        List<Fields> objects(String name) {
            return list(name).stream().map(element -> new Fields(cast(element, Map.class))).toList();
        }

        List<String> texts(String name) {
            return list(name).stream().map(element -> cast(element, String.class)).toList();
        }

        private List<?> list(String name) {
            List<?> list = cast(values.get(name), List.class);
            return list == null ? List.of() : list;
        }

        private static <T> T cast(Object value, Class<T> type) {
            if (value != null && !type.isInstance(value)) {
                throw new SyntaxException("a value is not of the expected type");
            }
            return type.cast(value);
        }
    }

    static Writer writer() {
        return new Writer("");
    }

    /** An object for a request. */
    record Writer(String fields) {

        Writer with(String name, String value) {
            return raw(name, quote(value));
        }

        Writer with(String name, int value) {
            return raw(name, Integer.toString(value));
        }

        Writer with(String name, List<String> values) {
            return raw(name, "[" + String.join(",", values.stream().map(Json::quote).toList()) + "]");
        }

        /** @param json must be valid JSON */
        Writer raw(String name, String json) {
            return new Writer(fields + (fields.isEmpty() ? "" : ",") + quote(name) + ":" + json);
        }

        @Override
        public String toString() {
            return "{" + fields + "}";
        }
    }

    static String quote(String text) {
        StringBuilder result = new StringBuilder(text.length() + 2).append('"');
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if (c == '"' || c == '\\') {
                result.append('\\').append(c);
            } else if (c < ' ') {
                result.append(String.format("\\u%04x", (int) c));
            } else {
                result.append(c);
            }
        }
        return result.append('"').toString();
    }
}
