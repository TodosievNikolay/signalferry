package io.github.todosievnikolay.signalferry.endpoint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.todosievnikolay.signalferry.encryption.Encryption;
import io.github.todosievnikolay.signalferry.signature.SigningSecret;
import io.github.todosievnikolay.signalferry.support.TestProperties;
import java.util.Base64;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class SecretCipherTest {

    private final SecretCipher cipher = cipher(TestProperties.MASTER_KEY);
    private final UUID endpoint = UUID.randomUUID();
    private final SigningSecret secret = SigningSecret.generate();

    @Test
    void decryptsWhatItEncrypted() {
        assertThat(cipher.decrypt(cipher.encrypt(secret, endpoint), endpoint).toBytes()).isEqualTo(secret.toBytes());
    }

    @Test
    void theSameSecretNeverLooksTheSame() {
        assertThat(cipher.encrypt(secret, endpoint)).isNotEqualTo(cipher.encrypt(secret, endpoint));
    }

    @Test
    void aCiphertextWorksOnlyForItsEndpointAndUnchanged() {
        byte[] encrypted = cipher.encrypt(secret, endpoint);
        assertThatThrownBy(() -> cipher.decrypt(encrypted, UUID.randomUUID())).isInstanceOf(IllegalStateException.class);

        encrypted[encrypted.length - 1] ^= 1;
        assertThatThrownBy(() -> cipher.decrypt(encrypted, endpoint)).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void anotherMasterKeyCannotRead() {
        SecretCipher other = cipher(Base64.getEncoder().encodeToString(new byte[32]));

        assertThatThrownBy(() -> other.decrypt(cipher.encrypt(secret, endpoint), endpoint))
                .isInstanceOf(IllegalStateException.class);
    }

    @Test
    void aBadMasterKeyStopsTheStart() {
        assertThatThrownBy(() -> cipher("dG9vIHNob3J0")).hasMessageContaining("exactly 32 bytes");
        assertThatThrownBy(() -> cipher("not base64!")).hasMessageContaining("not valid base64");
    }

    private static SecretCipher cipher(String masterKey) {
        return new SecretCipher(new Encryption(TestProperties.create(false, false, masterKey)));
    }
}
