package io.github.todosievnikolay.signalferry.web;

import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;

/**
 * One page of a list.
 *
 * @param data       the entries
 * @param nextCursor pass it as {@code cursor} to get the next page; null on the last page
 */
public record Page<T>(List<T> data, @Nullable UUID nextCursor) {

    /** Larger than any real id, so the first page needs no special query. */
    public static final UUID START = new UUID(-1L, -1L);

    public static final int MAX_LIMIT = 100;

    /** @param rows the result of a query with {@code limit + 1}: the extra row tells if there is a next page */
    public static <T> Page<T> of(List<T> rows, int limit, Function<T, UUID> id) {
        if (rows.size() <= limit) {
            return new Page<>(rows, null);
        }
        List<T> data = List.copyOf(rows.subList(0, limit));
        return new Page<>(data, id.apply(data.getLast()));
    }
}
