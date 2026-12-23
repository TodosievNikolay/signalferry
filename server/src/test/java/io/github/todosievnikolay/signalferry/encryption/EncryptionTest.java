package io.github.todosievnikolay.signalferry.encryption;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.todosievnikolay.signalferry.support.TestProperties;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class EncryptionTest {

    static final String OLD = TestProperties.MASTER_KEY;
    static final String NEW = "//79/Pv6+fj39vX08/Lx8O/u7ezr6uno5+bl5OPi4eA=";
    private static final byte[] TEXT = "secret".getBytes(StandardCharsets.UTF_8);

    private final UUID owner = UUID.randomUUID();

    static Encryption with(String masterKey, String... others) {
        return new Encryption(TestProperties.create(false, false, masterKey, others));
    }

    /** What versions before the ids of keys have written. */
    static byte[] withoutId(byte[] encrypted) {
        byte[] rest = Arrays.copyOfRange(encrypted, 1 + Encryption.ID_BYTES, encrypted.length);
        return ByteBuffer.allocate(1 + rest.length).put(Encryption.VERSION_WITHOUT_ID).put(rest).array();
    }

    @Test
    void onlyTheCurrentKeyEncryptsAndTheOthersStillRead() {
        Encryption during = with(NEW, OLD);

        assertThat(during.decrypt(with(OLD).encrypt(TEXT, owner), owner)).isEqualTo(TEXT);
        assertThat(with(NEW).decrypt(during.encrypt(TEXT, owner), owner)).isEqualTo(TEXT);
        // a node that knows the new key only for reading, which is the first step of a replacement
        assertThat(with(OLD, NEW).decrypt(during.encrypt(TEXT, owner), owner)).isEqualTo(TEXT);
        assertThat(with(OLD).decrypt(with(OLD, NEW).encrypt(TEXT, owner), owner)).isEqualTo(TEXT);
    }

    @Test
    void aMissingKeyIsNamed() {
        byte[] encrypted = with(NEW).encrypt(TEXT, owner);

        assertThatThrownBy(() -> with(OLD).decrypt(encrypted, owner)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining(with(NEW).currentId());
    }

    @Test
    void theIdBelongsToTheKeyAndDoesNotRevealIt() {
        assertThat(with(OLD).currentId()).isEqualTo(with(OLD, NEW).currentId()).hasSize(16).isNotEqualTo(with(NEW).currentId());
        assertThat(with(NEW, OLD).ids()).containsExactly(with(NEW).currentId(), with(OLD).currentId());
        // OLD is 00 01 02 …
        assertThat(with(OLD).currentId()).doesNotStartWith("0001");
        assertThat(with(OLD, OLD).ids()).hasSize(1);
    }

    @Test
    void valuesFromBeforeTheIdsAreStillRead() {
        byte[] old = withoutId(with(OLD).encrypt(TEXT, owner));

        assertThat(with(OLD).decrypt(old, owner)).isEqualTo(TEXT);
        assertThat(with(NEW, OLD).decrypt(old, owner)).isEqualTo(TEXT);
        assertThatThrownBy(() -> with(NEW).decrypt(old, owner)).hasMessageContaining("SIGNALFERRY_OTHER_MASTER_KEYS");
        assertThatThrownBy(() -> with(OLD).decrypt(old, UUID.randomUUID())).isInstanceOf(IllegalStateException.class);
    }

    @Test
    void whatIsNoEncryptedValueIsRefused() {
        byte[] encrypted = with(OLD).encrypt(TEXT, owner);
        for (byte[] wrong : new byte[][] {{}, {1}, {2}, {3, 4, 5}, Arrays.copyOf(encrypted, 21), TEXT}) {
            assertThatThrownBy(() -> with(OLD).decrypt(wrong, owner)).isInstanceOf(IllegalStateException.class);
        }
        for (int i = 0; i < encrypted.length; i++) {
            byte[] changed = encrypted.clone();
            changed[i] ^= 1;
            assertThatThrownBy(() -> with(OLD).decrypt(changed, owner)).isInstanceOf(IllegalStateException.class);
        }
    }

    @Test
    void aBadOtherKeyStopsTheStart() {
        assertThatThrownBy(() -> with(OLD, "dG9vIHNob3J0"))
                .hasMessage("signalferry.other-master-keys must be exactly 32 bytes in base64");
        assertThatThrownBy(() -> with(OLD, "not base64!")).hasMessage("signalferry.other-master-keys is not valid base64");
    }
}
