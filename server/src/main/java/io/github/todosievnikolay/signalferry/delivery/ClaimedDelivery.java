package io.github.todosievnikolay.signalferry.delivery;

import io.github.todosievnikolay.signalferry.message.DeliveryLines.Line;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;

/**
 * A delivery this node may send until its lease ends.
 *
 * @param line          null if the message has no ordering key
 * @param template      null if the event is sent as it is, see BodyTemplate
 * @param encryptedHeaders null if there are none that somebody has chosen, see EndpointHeaders
 * @param leaseId       must still be in the row when the result is saved, otherwise another node has taken over
 * @param attemptNumber this attempt, counted from 1 over the whole life of the delivery
 * @param roundAttempts this attempt, counted from 1 since the last manual replay
 */
record ClaimedDelivery(UUID id, UUID leaseId, UUID messageId, UUID endpointId, @Nullable Line line, String url,
        String body, @Nullable String template, byte @Nullable [] encryptedHeaders, List<byte[]> encryptedSecrets,
        int attemptNumber, int roundAttempts) {
}
