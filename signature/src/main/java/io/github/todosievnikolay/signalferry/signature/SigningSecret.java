package io.github.todosievnikolay.signalferry.signature;

import java.security.SecureRandom;
import java.util.Base64;

/**
 * A symmetric signing secret as defined by Standard Webhooks: 24 to 64 random bytes, written as {@code whsec_<base64>}.
 */
public final class SigningSecret {

    public static final String PREFIX = "whsec_";

    private static final int GENERATED_BYTES = 32;
    private static final int MIN_BYTES = 24;
    private static final int MAX_BYTES = 64;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final byte[] key;

    private SigningSecret(byte[] key) {
        if (key.length < MIN_BYTES || key.length > MAX_BYTES) {
            throw new IllegalArgumentException("a signing secret must be 24 to 64 bytes long");
        }
        this.key = key;
    }

    public static SigningSecret generate() {
        byte[] key = new byte[GENERATED_BYTES];
        RANDOM.nextBytes(key);
        return new SigningSecret(key);
    }

    /** Accepts the secret with or without the {@code whsec_} prefix. */
    public static SigningSecret parse(String serialized) {
        String base64 = serialized.startsWith(PREFIX) ? serialized.substring(PREFIX.length()) : serialized;
        return new SigningSecret(Base64.getDecoder().decode(base64));
    }

    public static SigningSecret ofBytes(byte[] key) {
        return new SigningSecret(key.clone());
    }

    public byte[] toBytes() {
        return key.clone();
    }

    public String serialize() {
        return PREFIX + Base64.getEncoder().encodeToString(key);
    }

    /** Never prints the key, so a secret cannot leak through a log statement. */
    @Override
    public String toString() {
        return PREFIX + "***";
    }
}
