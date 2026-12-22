package io.github.todosievnikolay.signalferry.signature;

import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.time.Instant;
import java.util.Base64;
import java.util.List;
import java.util.stream.Collectors;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;

/**
 * Computes {@code v1} signatures: {@code base64(HMAC-SHA256(secret, "id.timestamp.body"))}.
 */
public final class WebhookSignature {

    public static final String ID_HEADER = "webhook-id";
    public static final String TIMESTAMP_HEADER = "webhook-timestamp";
    public static final String SIGNATURE_HEADER = "webhook-signature";

    static final String VERSION_PREFIX = "v1,";

    private static final String ALGORITHM = "HmacSHA256";

    private WebhookSignature() {
    }

    public static String sign(SigningSecret secret, String id, Instant timestamp, byte[] body) {
        return VERSION_PREFIX + Base64.getEncoder().encodeToString(mac(secret, id, timestamp.getEpochSecond(), body));
    }

    /**
     * Builds the header value for several secrets at once. While a secret is being rotated both the old and the new
     * one are active, and the receiver accepts the request if any signature matches.
     */
    public static String header(List<SigningSecret> secrets, String id, Instant timestamp, byte[] body) {
        return secrets.stream().map(secret -> sign(secret, id, timestamp, body)).collect(Collectors.joining(" "));
    }

    static byte[] mac(SigningSecret secret, String id, long epochSecond, byte[] body) {
        try {
            Mac mac = Mac.getInstance(ALGORITHM);
            mac.init(new SecretKeySpec(secret.toBytes(), ALGORITHM));
            mac.update((id + "." + epochSecond + ".").getBytes(StandardCharsets.UTF_8));
            return mac.doFinal(body);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 must be available on every Java platform", e);
        }
    }
}
