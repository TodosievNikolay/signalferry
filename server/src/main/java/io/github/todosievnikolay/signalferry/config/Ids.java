package io.github.todosievnikolay.signalferry.config;

import java.security.SecureRandom;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

/**
 * Generates UUID version 7: 48 bits of time, then a counter, then randomness.
 *
 * <p>Ids created later sort later. New rows therefore land at the end of the index instead of all over it, and
 * {@code order by id desc} means "newest first", which gives cursor pagination without an extra column.
 */
public final class Ids {

    private static final SecureRandom RANDOM = new SecureRandom();
    /** Milliseconds shifted left by 12 bits, plus a 12-bit counter that keeps ids of one millisecond in order. */
    private static final AtomicLong LAST = new AtomicLong();

    private Ids() {
    }

    /** Every id that is created at this time or later is larger, so an index on ids also answers "since when". */
    public static UUID lowestAt(Instant time) {
        return new UUID(time.toEpochMilli() << 16 | 0x7000, 0x8000_0000_0000_0000L);
    }

    public static UUID next() {
        long now = System.currentTimeMillis() << 12;
        // if the clock stands still or steps back, continue from the last value; an overflow borrows from the future
        long ticks = LAST.updateAndGet(last -> Math.max(now, last + 1));
        long millis = ticks >>> 12;
        long counter = ticks & 0xFFF;
        long high = millis << 16 | 0x7000 | counter;
        long low = RANDOM.nextLong() & 0x3FFF_FFFF_FFFF_FFFFL | 0x8000_0000_0000_0000L;
        return new UUID(high, low);
    }
}
