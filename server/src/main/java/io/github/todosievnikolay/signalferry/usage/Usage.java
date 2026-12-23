package io.github.todosievnikolay.signalferry.usage;

import io.swagger.v3.oas.annotations.media.Schema;
import java.time.LocalDate;
import org.jspecify.annotations.Nullable;

/**
 * What a tenant has sent in this calendar month.
 *
 * @param until            the first day that counts for the next month
 * @param messages         every message counts once, however many endpoints get it; tests count too
 * @param messagesPerMonth null if there is no limit
 * @param softLimit        whether messages over the limit are accepted as well
 * @param plan             null if this installation has no plans
 */
public record Usage(
        @Schema(description = "The first day of this month in UTC") LocalDate from,
        @Schema(description = "The day in UTC when counting starts again") LocalDate until,
        @Schema(description = "Every message counts once, however many endpoints get it; tests count too") long messages,
        @Schema(description = "Null if there is no limit") @Nullable Long messagesPerMonth,
        @Schema(description = "Whether messages over the limit are accepted as well") boolean softLimit,
        @Schema(description = "Null if this installation has no plans") @Nullable String plan) {

    static final int WARN_AT_PERCENT = 80;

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
