package io.github.todosievnikolay.signalferry.endpoint;

import io.github.todosievnikolay.signalferry.encryption.Encryption;
import io.github.todosievnikolay.signalferry.signature.SigningSecret;
import java.util.UUID;
import org.springframework.stereotype.Component;

/**
 * Encrypts signing secrets before they reach the database, so a stolen backup is not enough to forge webhooks. Unlike
 * API keys they cannot be hashed: the server needs the real value to sign.
 */
@Component
public class SecretCipher {

    private final Encryption encryption;

    SecretCipher(Encryption encryption) {
        this.encryption = encryption;
    }

    public byte[] encrypt(SigningSecret secret, UUID endpointId) {
        return encryption.encrypt(secret.toBytes(), endpointId);
    }

    public SigningSecret decrypt(byte[] encrypted, UUID endpointId) {
        return SigningSecret.ofBytes(encryption.decrypt(encrypted, endpointId));
    }
}
