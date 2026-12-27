package io.github.todosievnikolay.signalferry.usage;

import java.time.LocalDate;
import org.jspecify.annotations.Nullable;

/**
 * What an account has sent in this calendar month.
 *
 * @param from             the first day of this month in UTC
 * @param until            the day in UTC when counting starts again
 * @param messages         every message counts once, however many endpoints get it; tests count too
 * @param messagesPerMonth null if there is no limit
 * @param softLimit        whether messages over the limit are accepted as well
 * @param plan             null if this installation has no plans
 */
public record Usage(LocalDate from, LocalDate until, long messages, @Nullable Long messagesPerMonth,
        boolean softLimit, @Nullable String plan) {

    public static final int WARN_AT_PERCENT = 80;

    public boolean usedUp() {
        return messagesPerMonth != null && messages >= messagesPerMonth;
    }

    public boolean almostUsedUp() {
        return !usedUp() && percent() >= WARN_AT_PERCENT;
    }

    /** Rounded down, and at most 100. */
    public int percent() {
        return messagesPerMonth == null ? 0 : (int) Math.min(100, Math.floor(100.0 * messages / messagesPerMonth));
    }
}
