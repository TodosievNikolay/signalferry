package io.github.todosievnikolay.signalferry.tenant;

/**
 * What one tenant may use.
 *
 * @param messagesPerSecond on average; short bursts may be higher
 * @param endpoints         of all consumers together
 * @param payloadBytes      size of the payload of one message
 * @param retentionDays     messages and their deliveries are deleted after this time
 */
public record TenantLimits(int messagesPerSecond, int endpoints, int payloadBytes, int retentionDays) {

    private static final int BURST_SECONDS = 10;

    /** What a tenant that was quiet for a while may send at once: events rarely come evenly. */
    public long burst() {
        return (long) messagesPerSecond * BURST_SECONDS;
    }
}
