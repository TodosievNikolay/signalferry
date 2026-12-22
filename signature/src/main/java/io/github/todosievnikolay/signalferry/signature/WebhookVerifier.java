package io.github.todosievnikolay.signalferry.signature;

import java.security.MessageDigest;
import java.time.Clock;
import java.time.Duration;
import java.util.Base64;

/**
 * Receiver side: proves that a request came from the sender, was not changed and is not an old one replayed.
 *
 * <p>Verify the raw request body. Parsing the JSON and writing it again may change bytes and break the signature.
 */
public final class WebhookVerifier {

    public static final Duration DEFAULT_TOLERANCE = Duration.ofMinutes(5);

    private final SigningSecret secret;
    private final Duration tolerance;
    private final Clock clock;

    public WebhookVerifier(SigningSecret secret) {
        this(secret, DEFAULT_TOLERANCE, Clock.systemUTC());
    }

    public WebhookVerifier(SigningSecret secret, Duration tolerance, Clock clock) {
        this.secret = secret;
        this.tolerance = tolerance;
        this.clock = clock;
    }

    /**
     * @throws WebhookVerificationException if the request must be rejected
     */
    public void verify(String id, String timestamp, String signatureHeader, byte[] body) {
        if (id == null || timestamp == null || signatureHeader == null) {
            throw new WebhookVerificationException("missing webhook headers");
        }
        long epochSecond = parseTimestamp(timestamp);
        // compared as numbers, so a huge timestamp cannot overflow an Instant
        long now = clock.instant().getEpochSecond();
        if (epochSecond < now - tolerance.toSeconds() || epochSecond > now + tolerance.toSeconds()) {
            throw new WebhookVerificationException("timestamp is outside the allowed tolerance");
        }

        byte[] expected = WebhookSignature.mac(secret, id, epochSecond, body);
        for (String candidate : signatureHeader.split(" ")) {
            if (candidate.startsWith(WebhookSignature.VERSION_PREFIX) && matches(expected, candidate)) {
                return;
            }
        }
        throw new WebhookVerificationException("no matching signature");
    }

    private static boolean matches(byte[] expected, String candidate) {
        try {
            byte[] actual = Base64.getDecoder().decode(candidate.substring(WebhookSignature.VERSION_PREFIX.length()));
            // constant time: an ordinary comparison would reveal how many leading bytes were right
            return MessageDigest.isEqual(expected, actual);
        } catch (IllegalArgumentException notBase64) {
            return false;
        }
    }

    private static long parseTimestamp(String timestamp) {
        try {
            return Long.parseLong(timestamp);
        } catch (NumberFormatException e) {
            throw new WebhookVerificationException("timestamp is not a number");
        }
    }
}
