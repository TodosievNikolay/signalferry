package io.github.todosievnikolay.signalferry.delivery;

import io.github.todosievnikolay.signalferry.endpoint.SecretCipher;
import io.github.todosievnikolay.signalferry.signature.SigningSecret;
import io.github.todosievnikolay.signalferry.signature.WebhookSignature;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/** Handles one claimed delivery from start to end: sign, send, save the result. */
@Component
class DeliveryWorker {

    static final String ATTEMPT_HEADER = "signalferry-attempt";

    private static final Logger log = LoggerFactory.getLogger(DeliveryWorker.class);

    private final DeliveryQueue queue;
    private final WebhookSender sender;
    private final SecretCipher cipher;
    private final RetryPolicy retries;
    private final MeterRegistry metrics;

    DeliveryWorker(DeliveryQueue queue, WebhookSender sender, SecretCipher cipher, RetryPolicy retries,
            MeterRegistry metrics) {
        this.queue = queue;
        this.sender = sender;
        this.cipher = cipher;
        this.retries = retries;
        this.metrics = metrics;
    }

    void process(ClaimedDelivery delivery) {
        AttemptResult result = attempt(delivery);
        Duration retryIn = result.delivered() || result.gone() ? null
                : retries.nextDelay(delivery.roundAttempts(), result.retryAfter()).orElse(null);

        boolean saved = queue.complete(delivery, result, retryIn, retries.cappedRetryAfter(result.retryAfter()));
        metrics.timer("signalferry.attempts", "outcome", result.outcome().name()).record(result.duration());
        if (!saved) {
            metrics.counter("signalferry.leases.lost").increment();
            log.warn("Lost the lease of delivery {}: the result {} is dropped", delivery.id(), result.outcome());
        }
    }

    private AttemptResult attempt(ClaimedDelivery delivery) {
        Instant startedAt = Instant.now();
        try {
            byte[] body = delivery.body().getBytes(StandardCharsets.UTF_8);
            return sender.send(delivery.url(), headers(delivery, startedAt, body), body);
        } catch (RuntimeException e) {
            // Saved like any other failure. If it were only thrown, the delivery would come back after every lease,
            // forever, and nobody would see why.
            log.error("Attempt {} of delivery {} failed inside SignalFerry", delivery.attemptNumber(), delivery.id(), e);
            return new AttemptResult(Outcome.INTERNAL_ERROR, null, "internal error", null, null, startedAt,
                    Duration.between(startedAt, Instant.now()));
        }
    }

    /** The timestamp is the time of this attempt, not of the event, so receivers can reject replayed requests. */
    private Map<String, String> headers(ClaimedDelivery delivery, Instant now, byte[] body) {
        List<SigningSecret> secrets = delivery.encryptedSecrets().stream()
                .map(encrypted -> cipher.decrypt(encrypted, delivery.endpointId())).toList();
        String id = delivery.messageId().toString();
        return Map.of(
                WebhookSignature.ID_HEADER, id,
                WebhookSignature.TIMESTAMP_HEADER, Long.toString(now.getEpochSecond()),
                WebhookSignature.SIGNATURE_HEADER, WebhookSignature.header(secrets, id, now, body),
                ATTEMPT_HEADER, Integer.toString(delivery.attemptNumber()));
    }
}
