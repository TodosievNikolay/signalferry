package io.github.todosievnikolay.signalferry.condition;

import io.github.todosievnikolay.signalferry.template.EventPath;
import io.github.todosievnikolay.signalferry.template.TemplateException;
import java.util.ArrayList;
import java.util.List;
import org.jspecify.annotations.Nullable;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Decides by the content of an event whether an endpoint gets it. All conditions have to be true.
 *
 * <p>This runs while somebody sends an event and waits for the answer. Whatever a customer has written here, it must neither
 * take long nor be a reason to refuse the event.
 */
public final class Conditions {

    public static final int MAX = 20;
    static final int MAX_VALUES = 50;
    static final int MAX_FIELD_LENGTH = 200;
    /** Of all of them together, as JSON. */
    static final int MAX_LENGTH = 10_000;
    /** How many comparisons there may be. Only long lists with many values can come near it. */
    static final int MAX_STEPS = 200_000;
    /** Searching this many characters is as much work as one comparison. */
    private static final int CHARACTERS_PER_STEP = 200;
    /** Reading a number takes longer than comparing two texts, and every character of a text makes it slower. */
    private static final int STEPS_PER_NUMBER = 10;

    private static final String ROOT = "data";
    private static final int MAX_QUOTE = 60;
    private static final TypeReference<List<Condition>> LIST = new TypeReference<>() {
    };

    private final List<Check> checks;

    private Conditions(List<Check> checks) {
        this.checks = checks;
    }

    /** @param path from the payload on, which is everything after {@code data} */
    private record Check(Condition condition, EventPath path) {
    }

    /**
     * @param broken the first condition that is not true; null if the event is sent
     * @param actual what the event has instead, for people
     */
    public record Verdict(@Nullable Condition broken, String actual) {

        private static final Verdict SENT = new Verdict(null, "");

        public boolean sent() {
            return broken == null;
        }
    }

    /** @throws ConditionException if somebody has to correct them */
    public static Conditions of(List<Condition> conditions) {
        if (conditions.size() > MAX) {
            throw new ConditionException("an endpoint can have " + MAX + " conditions and no more");
        }
        return new Conditions(conditions.stream().map(Conditions::check).toList());
    }

    private static Check check(Condition condition) {
        String field = condition.field();
        if (field.length() > MAX_FIELD_LENGTH) {
            throw new ConditionException("the field of a condition is longer than " + MAX_FIELD_LENGTH + " characters");
        }
        if (!field.startsWith(ROOT + ".")) {
            throw new ConditionException("the field \"" + field + "\" has to start with data. as in data.country");
        }
        Operator operator = condition.operator();
        List<String> values = condition.values();
        if (values.stream().anyMatch(value -> value.indexOf('\0') >= 0) || field.indexOf('\0') >= 0) {
            throw new ConditionException("a condition cannot contain the character with the number 0");
        }
        if (operator.needsValues() == values.isEmpty()) {
            throw new ConditionException("the condition for " + field + (values.isEmpty() ? " needs a value"
                    : " has a value, but " + operator + " needs none"));
        }
        if (values.size() > MAX_VALUES) {
            throw new ConditionException("the condition for " + field + " has more than " + MAX_VALUES + " values");
        }
        // an empty text is in every other one, so it would mean nothing
        if (values.contains("") && (operator == Operator.CONTAINS || operator == Operator.STARTS_WITH)) {
            throw new ConditionException("the condition for " + field + " has an empty value");
        }
        if (operator.comparesNumbers()) {
            if (values.size() > 1) {
                throw new ConditionException("the condition for " + field + " can have only one number");
            }
            if (Operator.number(values.getFirst()) == null) {
                throw new ConditionException("\"" + values.getFirst() + "\" in the condition for " + field + " is not a number");
            }
        }
        try {
            return new Check(condition, EventPath.parse(field).afterFirst());
        } catch (TemplateException e) {
            throw new ConditionException(e.getMessage());
        }
    }

    /** What the database keeps; null for none. */
    public @Nullable String toJson(JsonMapper json) {
        if (checks.isEmpty()) {
            return null;
        }
        String text = json.writeValueAsString(checks.stream().map(Check::condition).toList());
        if (text.length() > MAX_LENGTH) {
            throw new ConditionException("the conditions together are longer than " + MAX_LENGTH + " characters");
        }
        return text;
    }

    public static List<Condition> fromJson(JsonMapper json, @Nullable String text) {
        return text == null ? List.of() : json.readValue(text, LIST);
    }

    /** @param payload what stands under {@code data} in the webhook */
    public Verdict check(JsonNode payload) {
        Effort effort = new Effort();
        try {
            for (Check check : checks) {
                JsonNode found = check.path().find(payload, effort::spend);
                List<JsonNode> values = valuesOf(found);
                Operator operator = check.condition().operator();
                values.forEach(value -> effort.spend(costOf(value, operator, check.condition().values().size())));
                if (!operator.fits(values, check.condition().values())) {
                    return new Verdict(check.condition(), describe(found, values));
                }
            }
        } catch (TooMuchEffort e) {
            // one event too many is better than one that is lost
        }
        return Verdict.SENT;
    }

    private static int costOf(JsonNode value, Operator operator, int comparisons) {
        int length = value.isString() ? value.stringValue().length() : 0;
        return operator.comparesNumbers() || value.isNumber()
                ? STEPS_PER_NUMBER + Math.min(length, Operator.MAX_NUMBER_LENGTH) + comparisons
                : (1 + length / CHARACTERS_PER_STEP) * comparisons;
    }

    private static List<JsonNode> valuesOf(@Nullable JsonNode found) {
        if (found == null || found.isNull()) {
            return List.of();
        }
        return found.isArray() ? found.valueStream().filter(value -> !value.isNull()).toList() : List.of(found);
    }

    private static String describe(@Nullable JsonNode found, List<JsonNode> values) {
        if (values.isEmpty()) {
            return found != null && found.isArray() ? "an empty list" : "missing";
        }
        List<String> texts = new ArrayList<>();
        int length = 0;
        for (JsonNode value : values) {
            String text = value.isObject() ? "an object" : value.isArray() ? "a list" : value.asString();
            texts.add(text);
            length += text.length();
            if (length > MAX_QUOTE) {
                break;
            }
        }
        String all = String.join(", ", texts);
        return all.length() > MAX_QUOTE || texts.size() < values.size()
                ? all.substring(0, Math.min(all.length(), MAX_QUOTE)) + "…" : all;
    }

    private static final class Effort {

        private int steps;

        void spend(int amount) {
            steps += amount;
            if (steps > MAX_STEPS) {
                throw new TooMuchEffort();
            }
        }
    }

    private static final class TooMuchEffort extends RuntimeException {

        TooMuchEffort() {
            super(null, null, false, false);
        }
    }
}
