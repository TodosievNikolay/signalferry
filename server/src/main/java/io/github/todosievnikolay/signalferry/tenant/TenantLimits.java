package io.github.todosievnikolay.signalferry.tenant;

import org.jspecify.annotations.Nullable;

/**
 * What one tenant may use.
 *
 * @param messagesPerSecond on average; short bursts may be higher
 * @param endpoints         of all consumers together
 * @param payloadBytes      size of the payload of one message
 * @param retentionDays     messages and their deliveries are deleted after this time
 * @param messagesPerMonth  in a calendar month (UTC); null means that there is no such limit
 * @param softLimit         whether more messages than that are accepted as well
 * @param plan              null if this installation has no plans
 */
public record TenantLimits(int messagesPerSecond, int endpoints, int payloadBytes, int retentionDays,
        @Nullable Long messagesPerMonth, boolean softLimit, @Nullable String plan) {

    private static final int BURST_SECONDS = 10;

    /** What a tenant that was quiet for a while may send at once: events rarely come evenly. */
    public long burst() {
        return (long) messagesPerSecond * BURST_SECONDS;
    }
}
