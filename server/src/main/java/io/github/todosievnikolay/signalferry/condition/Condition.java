package io.github.todosievnikolay.signalferry.condition;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.constraints.NotNull;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;

/**
 * Something that has to be true for the content of an event.
 *
 * @param field    where the value is, written as in a template: {@code data.customer.country}. If there is a list, or a
 *                 {@code *} for all elements of one as in {@code data.items.*.sku}, it is enough that one element fits
 * @param operator CONTAINS and STARTS_WITH are about texts and see a difference between large and small letters. The next
 *                 four compare numbers. EXISTS and MISSING have no values; {@code null} counts as missing
 * @param values   one of them has to fit. For NOT_EQUALS none of them may be there, so it is also true if the field is
 *                 missing. Write numbers, {@code true} and {@code false} as texts too
 */
public record Condition(
        @Schema(example = "data.total") @NotNull String field,
        @Schema(example = "GREATER_THAN") @NotNull Operator operator,
        @Schema(example = "[\"100\"]") List<@NotNull String> values) {

    public Condition(String field, Operator operator, @Nullable List<String> values) {
        this.field = field;
        this.operator = operator;
        // the API may still have nulls in it, which the validation reports
        this.values = values == null ? List.of() : Collections.unmodifiableList(new ArrayList<>(values));
    }

    /** For people, for example "data.country is PL or DE". */
    public String describe() {
        return values.isEmpty() ? field + " " + operator.words() : field + " " + operator.words() + " "
                + values.stream().map(value -> value.isEmpty() ? "empty" : value).collect(Collectors.joining(" or "));
    }
}
