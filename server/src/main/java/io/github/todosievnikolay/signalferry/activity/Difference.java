package io.github.todosievnikolay.signalferry.activity;

import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import org.jspecify.annotations.Nullable;

/** Describes a change in words, and notices when there was none. */
public final class Difference {

    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm 'UTC'").withZone(ZoneOffset.UTC);

    private final List<String> parts = new ArrayList<>();

    /** A moment inside a sentence. */
    public static String time(Instant instant) {
        return TIME.format(instant);
    }

    public Difference compare(String what, @Nullable Object before, @Nullable Object after) {
        if (!Objects.equals(before, after)) {
            parts.add(what + ": " + (before == null ? "none" : before) + " → " + (after == null ? "none" : after));
        }
        return this;
    }

    /** For values that are too long for the log. */
    public Difference mention(String what, @Nullable Object before, @Nullable Object after) {
        if (!Objects.equals(before, after)) {
            parts.add(what);
        }
        return this;
    }

    public boolean isEmpty() {
        return parts.isEmpty();
    }

    @Override
    public String toString() {
        return String.join("; ", parts);
    }
}
