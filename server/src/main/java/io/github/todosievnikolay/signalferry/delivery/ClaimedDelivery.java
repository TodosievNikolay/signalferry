package io.github.todosievnikolay.signalferry.delivery;

import java.util.List;
import java.util.UUID;

/**
 * A delivery this node may send until its lease ends.
 *
 * @param leaseId       must still be in the row when the result is saved, otherwise another node has taken over
 * @param attemptNumber this attempt, counted from 1 over the whole life of the delivery
 * @param roundAttempts this attempt, counted from 1 since the last manual replay
 */
record ClaimedDelivery(UUID id, UUID leaseId, UUID messageId, UUID endpointId, String url, String body,
        List<byte[]> encryptedSecrets, int attemptNumber, int roundAttempts) {
}
