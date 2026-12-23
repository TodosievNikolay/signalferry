package io.github.todosievnikolay.signalferry.encryption;

import io.github.todosievnikolay.signalferry.config.SignalFerryProperties;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import javax.crypto.Cipher;
import javax.crypto.Mac;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;

/**
 * Encrypts with AES-256-GCM and the master key what must not be readable in a stolen backup.
 *
 * <p>Format: one version byte, the 8-byte id of the master key, a 12-byte nonce, then the ciphertext with its tag. The
 * id of the owner is authenticated too, so a ciphertext copied to another row does not decrypt.
 *
 * <p>Only one master key encrypts. The others can still read, so that a key can be replaced while the server works, see
 * {@link MasterKeyRotation}.
 */
@Component
public class Encryption {

    static final byte VERSION = 2;
    /** Without the id of the key, from the time when there was only one. It is still read, but not written any more. */
    static final byte VERSION_WITHOUT_ID = 1;
    static final int ID_BYTES = 8;
    private static final int KEY_BYTES = 32;
    private static final int NONCE_BYTES = 12;
    private static final int TAG_BITS = 128;

    private final String currentId;
    /** By id, the current one first. */
    private final Map<String, SecretKeySpec> keys = new LinkedHashMap<>();
    private final SecureRandom random = new SecureRandom();

    public Encryption(SignalFerryProperties properties) {
        this.currentId = add("signalferry.master-key", properties.masterKey());
        properties.otherMasterKeys().forEach(key -> add("signalferry.other-master-keys", key));
    }

    private String add(String setting, String base64) {
        byte[] bytes;
        try {
            bytes = Base64.getDecoder().decode(base64);
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException(setting + " is not valid base64");
        }
        if (bytes.length != KEY_BYTES) {
            throw new IllegalArgumentException(setting + " must be exactly 32 bytes in base64");
        }
        String id = idOf(bytes);
        keys.putIfAbsent(id, new SecretKeySpec(bytes, "AES"));
        return id;
    }

    /** Says which key it is and nothing about the key itself. */
    private static String idOf(byte[] key) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(key, "HmacSHA256"));
            byte[] hash = mac.doFinal("SignalFerry master key id".getBytes(StandardCharsets.US_ASCII));
            return HexFormat.of().formatHex(hash, 0, ID_BYTES);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 must be available on every Java platform", e);
        }
    }

    /** The id of the key that encrypts. */
    String currentId() {
        return currentId;
    }

    /** The ids of all keys that can read, the current one first. */
    Set<String> ids() {
        return Collections.unmodifiableSet(keys.keySet());
    }

    /** What every value starts with that the current key has encrypted. */
    byte[] currentPrefix() {
        return ByteBuffer.allocate(1 + ID_BYTES).put(VERSION).put(HexFormat.of().parseHex(currentId)).array();
    }

    public byte[] encrypt(byte[] plain, UUID owner) {
        byte[] nonce = new byte[NONCE_BYTES];
        random.nextBytes(nonce);
        byte[] ciphertext;
        try {
            ciphertext = apply(Cipher.ENCRYPT_MODE, keys.get(currentId), nonce, owner, plain);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("cannot encrypt", e);
        }
        byte[] prefix = currentPrefix();
        return ByteBuffer.allocate(prefix.length + NONCE_BYTES + ciphertext.length).put(prefix).put(nonce).put(ciphertext)
                .array();
    }

    public byte[] decrypt(byte[] encrypted, UUID owner) {
        byte version = encrypted.length == 0 ? 0 : encrypted[0];
        int start = switch (version) {
            case VERSION -> 1 + ID_BYTES;
            case VERSION_WITHOUT_ID -> 1;
            default -> throw new IllegalStateException("unknown format of an encrypted value");
        };
        if (encrypted.length <= start + NONCE_BYTES) {
            throw new IllegalStateException("an encrypted value is too short");
        }
        byte[] nonce = Arrays.copyOfRange(encrypted, start, start + NONCE_BYTES);
        byte[] ciphertext = Arrays.copyOfRange(encrypted, start + NONCE_BYTES, encrypted.length);
        if (version == VERSION_WITHOUT_ID) {
            return decryptWithAnyKey(nonce, owner, ciphertext);
        }
        String id = HexFormat.of().formatHex(encrypted, 1, start);
        SecretKeySpec key = keys.get(id);
        if (key == null) {
            throw new IllegalStateException("a value is encrypted with master key " + id + ", which this server does not have");
        }
        try {
            return apply(Cipher.DECRYPT_MODE, key, nonce, owner, ciphertext);
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("an encrypted value was changed or belongs to something else", e);
        }
    }

    private byte[] decryptWithAnyKey(byte[] nonce, UUID owner, byte[] ciphertext) {
        for (SecretKeySpec key : keys.values()) {
            try {
                return apply(Cipher.DECRYPT_MODE, key, nonce, owner, ciphertext);
            } catch (GeneralSecurityException wrongKey) {
                // the tag shows for certain whether it is the right one, so the next one can be tried
            }
        }
        throw new IllegalStateException("no master key of this server can read an encrypted value; was the key replaced "
                + "without adding the old one to SIGNALFERRY_OTHER_MASTER_KEYS?");
    }

    private static byte[] apply(int mode, SecretKeySpec key, byte[] nonce, UUID owner, byte[] input)
            throws GeneralSecurityException {
        Cipher cipher = Cipher.getInstance("AES/GCM/NoPadding");
        cipher.init(mode, key, new GCMParameterSpec(TAG_BITS, nonce));
        cipher.updateAAD(ByteBuffer.allocate(16)
                .putLong(owner.getMostSignificantBits()).putLong(owner.getLeastSignificantBits()).flip());
        return cipher.doFinal(input);
    }
}
