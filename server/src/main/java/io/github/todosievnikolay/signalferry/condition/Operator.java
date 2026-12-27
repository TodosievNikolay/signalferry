package io.github.todosievnikolay.signalferry.condition;

import java.math.BigDecimal;
import java.util.List;
import java.util.function.IntPredicate;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/** How the value in an event is compared with the values of a condition. */
public enum Operator {

    EQUALS("is"),
    NOT_EQUALS("is not"),
    CONTAINS("contains"),
    STARTS_WITH("starts with"),
    GREATER_THAN("is greater than"),
    AT_LEAST("is at least"),
    LESS_THAN("is less than"),
    AT_MOST("is at most"),
    EXISTS("exists"),
    MISSING("is missing");

    /** Longer ones are texts that happen to consist of digits. */
    static final int MAX_NUMBER_LENGTH = 100;

    private final String words;

    Operator(String words) {
        this.words = words;
    }

    /** What stands between the field and the values in a sentence. */
    public String words() {
        return words;
    }

    public boolean needsValues() {
        return this != EXISTS && this != MISSING;
    }

    boolean comparesNumbers() {
        return switch (this) {
            case GREATER_THAN, AT_LEAST, LESS_THAN, AT_MOST -> true;
            default -> false;
        };
    }

    /** @param found what the event has at the place of the field, without nulls; the elements if there is a list */
    boolean fits(List<JsonNode> found, List<String> values) {
        return switch (this) {
            case EXISTS -> !found.isEmpty();
            case MISSING -> found.isEmpty();
            case NOT_EQUALS -> !EQUALS.fits(found, values);
            default -> {
                // reading a number is the slow part, so it happens once for every value and not for every pair
                List<Side> wanted = values.stream().map(Side::of).toList();
                yield found.stream().filter(value -> !value.isContainer()).anyMatch(value -> {
                    Side actual = comparesNumbers() || value.isNumber() ? Side.of(value.asString()) : new Side(value.asString(), null);
                    return wanted.stream().anyMatch(side -> fits(actual, side));
                });
            }
        };
    }

    /** @param number null if it is not one, or if it must not be compared as one */
    private record Side(String text, @Nullable BigDecimal number) {

        /** Many programs send amounts as texts, so {@code "49.90"} counts as a number too. */
        static Side of(String text) {
            return new Side(text, Operator.number(text));
        }

        boolean compare(Side wanted, IntPredicate expected) {
            return number != null && wanted.number != null && expected.test(number.compareTo(wanted.number));
        }
    }

    private boolean fits(Side actual, Side wanted) {
        return switch (this) {
            case EQUALS -> actual.text().equals(wanted.text()) || actual.compare(wanted, difference -> difference == 0);
            case CONTAINS -> actual.text().contains(wanted.text());
            case STARTS_WITH -> actual.text().startsWith(wanted.text());
            case GREATER_THAN -> actual.compare(wanted, difference -> difference > 0);
            case AT_LEAST -> actual.compare(wanted, difference -> difference >= 0);
            case LESS_THAN -> actual.compare(wanted, difference -> difference < 0);
            case AT_MOST -> actual.compare(wanted, difference -> difference <= 0);
            case NOT_EQUALS, EXISTS, MISSING -> throw new IllegalStateException("not about a single value");
        };
    }

    static @Nullable BigDecimal number(String text) {
        if (text.length() > MAX_NUMBER_LENGTH) {
            return null;
        }
        try {
            return new BigDecimal(text);
        } catch (NumberFormatException e) {
            return null;
        }
    }
}
