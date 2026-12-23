package io.github.todosievnikolay.signalferry.config;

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
 * Encrypts with AES-256-GCM and the master key what must not be readable in a stolen backup.
 *
 * <p>Format: one version byte, a 12-byte nonce, then the ciphertext with its tag. The id of the owner is authenticated
 * too, so a ciphertext copied to another row does not decrypt.
 */
@Component
public class Encryption {

    private static final byte VERSION = 1;
    private static final int KEY_BYTES = 32;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final SecretKeySpec key;
    private final SecureRandom random = new SecureRandom();

    public Encryption(SignalFerryProperties properties) {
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

    public byte[] encrypt(byte[] plain, UUID owner) {
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        byte[] ciphertext = apply(Cipher.ENCRYPT_MODE, nonce, owner, plain);
        return ByteBuffer.allocate(1 + NONCE_BYTES + ciphertext.length).put(VERSION).put(nonce).put(ciphertext).array();
    }

    public byte[] decrypt(byte[] encrypted, UUID owner) {
        ByteBuffer buffer = ByteBuffer.wrap(encrypted);
        if (buffer.remaining() <= 1 + NONCE_BYTES || buffer.get() != VERSION) {
            throw new IllegalStateException("unknown format of an encrypted value");
        }
        byte[] nonce = new byte[NONCE_BYTES];
        buffer.get(nonce);
        byte[] ciphertext = new byte[buffer.remaining()];
        buffer.get(ciphertext);
        return apply(Cipher.DECRYPT_MODE, nonce, owner, ciphertext);
    }

    private byte[] apply(int mode, byte[] nonce, UUID owner, byte[] input) {
        try {
            Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
            cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, nonce));
            cipher.updateAAD(ByteBuffer.allocate(16)
                    .putLong(owner.getMostSignificantBits()).putLong(owner.getLeastSignificantBits()).flip());
            return cipher.doFinal(input);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("cannot process an encrypted value; was the master key changed?", e);
        }
    }
}
