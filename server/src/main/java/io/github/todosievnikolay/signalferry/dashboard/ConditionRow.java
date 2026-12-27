package io.github.todosievnikolay.signalferry.dashboard;

import io.github.todosievnikolay.signalferry.condition.Condition;
import io.github.todosievnikolay.signalferry.condition.Operator;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.springframework.util.MultiValueMap;

/**
 * One line of the form with the conditions, as somebody has typed it.
 *
 * @param values with commas between them. A value that contains a comma stands in quotation marks, and a quotation mark
 *               inside of those is written twice
 */
public record ConditionRow(String field, Operator operator, String values) {

    static final ConditionRow EMPTY = new ConditionRow("", Operator.EQUALS, "");

    static ConditionRow of(Condition condition) {
        return new ConditionRow(condition.field(), condition.operator(),
                condition.values().stream().map(ConditionRow::quoteIfNeeded).collect(Collectors.joining(", ")));
    }

    /** Not with parameters of the type List: Spring would take a single value with a comma in it for two. */
    static List<ConditionRow> read(MultiValueMap<String, String> form) {
        List<String> fields = form.getOrDefault("field", List.of());
        List<String> operators = form.getOrDefault("operator", List.of());
        List<String> values = form.getOrDefault("values", List.of());
        return IntStream.range(0, Math.min(fields.size(), Math.min(operators.size(), values.size())))
                .mapToObj(i -> new ConditionRow(fields.get(i).strip(), operator(operators.get(i)), values.get(i).strip()))
                .toList();
    }

    private static Operator operator(String name) {
        for (Operator operator : Operator.values()) {
            if (operator.name().equals(name)) {
                return operator;
            }
        }
        return Operator.EQUALS;
    }

    /** Nobody has started with this line yet. */
    boolean isEmpty() {
        return field.isEmpty() && values.isEmpty();
    }

    Condition condition() {
        // the page hides the values of these operators, so nobody could see what is wrong with them
        return new Condition(field, operator, operator.needsValues() ? split(values) : List.of());
    }

    private static List<String> split(String text) {
        List<String> values = new ArrayList<>();
        int position = 0;
        while (position < text.length()) {
            if (text.charAt(position) == ',' || Character.isWhitespace(text.charAt(position))) {
                position++;
            } else if (text.charAt(position) == '"') {
                StringBuilder value = new StringBuilder();
                position++;
                while (position < text.length() && (text.charAt(position) != '"' || text.startsWith("\"\"", position))) {
                    position += text.charAt(position) == '"' ? 1 : 0;
                    value.append(text.charAt(position++));
                }
                position++;
                values.add(value.toString());
            } else {
                int comma = text.indexOf(',', position);
                int end = comma < 0 ? text.length() : comma;
                values.add(text.substring(position, end).strip());
                position = end;
            }
        }
        return values.stream().distinct().toList();
    }

    private static String quoteIfNeeded(String value) {
        return value.isEmpty() || value.contains(",") || value.contains("\"") || !value.equals(value.strip())
                ? "\"" + value.replace("\"", "\"\"") + "\"" : value;
    }
}
