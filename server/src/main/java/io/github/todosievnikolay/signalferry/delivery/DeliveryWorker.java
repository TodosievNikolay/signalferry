package io.github.todosievnikolay.signalferry.delivery;

import io.github.todosievnikolay.signalferry.endpoint.EndpointHeaders;
import io.github.todosievnikolay.signalferry.endpoint.SecretCipher;
import io.github.todosievnikolay.signalferry.signature.SigningSecret;
import io.github.todosievnikolay.signalferry.signature.WebhookSignature;
import io.github.todosievnikolay.signalferry.template.BodyTemplate;
import io.github.todosievnikolay.signalferry.template.TemplateException;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;

/** Handles one claimed delivery from start to end: build the body, sign, send, save the result. */
@Component
class DeliveryWorker {

    static final String ATTEMPT_HEADER = "signalferry-attempt";

    private static final Logger log = LoggerFactory.getLogger(DeliveryWorker.class);

    private final DeliveryQueue queue;
    private final WebhookSender sender;
    private final SecretCipher cipher;
    private final EndpointHeaders chosenHeaders;
    private final RetryPolicy retries;
    private final MeterRegistry metrics;
    private final JsonMapper json;

    DeliveryWorker(DeliveryQueue queue, WebhookSender sender, SecretCipher cipher, EndpointHeaders chosenHeaders,
            RetryPolicy retries, MeterRegistry metrics, JsonMapper json) {
        this.queue = queue;
        this.sender = sender;
        this.cipher = cipher;
        this.chosenHeaders = chosenHeaders;
        this.retries = retries;
        this.metrics = metrics;
        this.json = json;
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
            byte[] body = body(delivery).getBytes(StandardCharsets.UTF_8);
            return sender.send(delivery.url(), chosenHeaders.decrypt(delivery.encryptedHeaders(), delivery.endpointId()),
                    headers(delivery, startedAt, body), body);
        } catch (TemplateException e) {
            return nothingSent(Outcome.TEMPLATE_FAILED, e.getMessage(), startedAt);
        } catch (RuntimeException e) {
            // Saved like any other failure. If it were only thrown, the delivery would come back after every lease,
            // forever, and nobody would see why.
            log.error("Attempt {} of delivery {} failed inside SignalFerry", delivery.attemptNumber(), delivery.id(), e);
            return nothingSent(Outcome.INTERNAL_ERROR, "internal error", startedAt);
        }
    }

    private static AttemptResult nothingSent(Outcome outcome, String error, Instant startedAt) {
        return new AttemptResult(outcome, null, error, null, null, startedAt, Duration.between(startedAt, Instant.now()));
    }

    /**
     * The template is used now and not when the message was accepted. After a mistake in it has been corrected, the next
     * attempt is right.
     */
    private String body(ClaimedDelivery delivery) {
        return delivery.template() == null ? delivery.body()
                : BodyTemplate.parse(json, delivery.template()).apply(delivery.body(), delivery.messageId()).body();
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
