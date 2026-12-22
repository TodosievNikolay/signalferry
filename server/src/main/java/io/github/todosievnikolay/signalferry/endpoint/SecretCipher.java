package io.github.todosievnikolay.signalferry.endpoint;

import io.github.todosievnikolay.signalferry.config.SignalFerryProperties;
import io.github.todosievnikolay.signalferry.signature.SigningSecret;
import java.nio.ByteBuffer;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * Encrypts signing secrets with AES-256-GCM before they reach the database, so a stolen backup is not enough to forge
 * webhooks. Unlike API keys they cannot be hashed: the server needs the real value to sign.
 *
 * <p>Format: one version byte, a 12-byte nonce, then the ciphertext with its tag. The endpoint id is authenticated
 * too, so a ciphertext copied to another endpoint does not decrypt.
 */
@Component
public class SecretCipher {

    private static final byte VERSION = 1;
    private static final int KEY_BYTES = 32;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    SecretCipher(SignalFerryProperties properties) {
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(properties.masterKey());
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("signalferry.master-key is not valid base64");
        }
        if (bytes.length != KEY_BYTES) {
            throw new IllegalArgumentException("signalferry.master-key must be exactly 32 bytes in base64");
        }
        this.key = new SecretKeySpec(bytes, "AES");
    }

    public byte[] encrypt(SigningSecret secret, UUID endpointId) {
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        byte[] ciphertext = apply(Cipher.ENCRYPT_MODE, nonce, endpointId, secret.toBytes());
        return ByteBuffer.allocate(1 + NONCE_BYTES + ciphertext.length).put(VERSION).put(nonce).put(ciphertext).array();
    }

    public SigningSecret decrypt(byte[] encrypted, UUID endpointId) {
        ByteBuffer buffer = ByteBuffer.wrap(encrypted);
        if (buffer.remaining() <= 1 + NONCE_BYTES || buffer.get() != VERSION) {
            throw new IllegalStateException("unknown format of an encrypted secret");
        }
        byte[] nonce = new byte[NONCE_BYTES];
        buffer.get(nonce);
        byte[] ciphertext = new byte[buffer.remaining()];
        buffer.get(ciphertext);
        return SigningSecret.ofBytes(apply(Cipher.DECRYPT_MODE, nonce, endpointId, ciphertext));
    }

    private byte[] apply(int mode, byte[] nonce, UUID endpointId, byte[] input) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(ByteBuffer.allocate(16)
                    .putLong(endpointId.getMostSignificantBits()).putLong(endpointId.getLeastSignificantBits()).flip());
            return cipher.doFinal(input);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("cannot process a signing secret; was the master key changed?", e);
        }
    }
}
