package io.github.todosievnikolay.signalferry.client;

import java.util.List;

/**
 * Something that has to be true for the content of an event, so that an endpoint gets it. For example
 * {@code Condition.of("data.country", Operator.EQUALS, "PL", "DE")}.
 *
 * @param field  where the value is, for example {@code data.customer.country}; {@code data.items.*.sku} stands for every
 *               element of a list, and it is enough if one of them fits
 * @param values one of them has to fit; empty for {@link Operator#EXISTS} and {@link Operator#MISSING}
 */
public record Condition(String field, Operator operator, List<String> values) {

    public enum Operator {
        EQUALS,
        /** None of the values is there. This is also true if the field is missing. */
        NOT_EQUALS,
        CONTAINS,
        STARTS_WITH,
        /** This one and the next three compare numbers. */
        GREATER_THAN,
        AT_LEAST,
        LESS_THAN,
        AT_MOST,
        EXISTS,
        MISSING,
        /** The server is newer than this library and knows more. */
        UNKNOWN
    }

    public Condition {
        values = List.copyOf(values);
    }

    /** @param values numbers, true and false are written as texts too */
    public static Condition of(String field, Operator operator, String... values) {
        return new Condition(field, operator, List.of(values));
    }

    String json() {
        return Json.writer().with("field", field).with("operator", operator.name()).with("values", values).toString();
    }

    static Condition read(Json.Fields fields) {
        return new Condition(fields.text("field"), fields.oneOf("operator", Operator.class, Operator.UNKNOWN), fields.texts("values"));
    }
}
