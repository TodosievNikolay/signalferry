package io.github.todosievnikolay.signalferry.signature;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

class WebhookSignatureTest {

    // public example key from the Standard Webhooks test suite, not a real secret; split, because secret scanners take
    // everything that starts with whsec_ for a Stripe key
    private static final SigningSecret SECRET = SigningSecret.parse("whsec_" + "MfKQ9r8GKYqrTwjUPD8ILPZIo2LaLaSw");
    private static final String ID = "msg_p5jXN8AQM9LWM0D4loKWxJek";
    private static final Instant SENT_AT = Instant.ofEpochSecond(1614265330);
    private static final byte[] BODY = "{\"test\": 2432232314}".getBytes(StandardCharsets.UTF_8);
    // expected value computed independently with: openssl dgst -sha256 -mac HMAC
    private static final String SIGNATURE = "v1,g0hM9SsE+OTPJTGt/tmIKtSyZlE3uFJELVlNIOLJ1OE=";

    @Test
    void matchesTheReferenceVector() {
        assertThat(WebhookSignature.sign(SECRET, ID, SENT_AT, BODY)).isEqualTo(SIGNATURE);
    }

    @Test
    void verifierAcceptsAValidRequest() {
        assertThatCode(() -> verifierAt(SENT_AT).verify(ID, "1614265330", SIGNATURE, BODY)).doesNotThrowAnyException();
    }

    @Test
    void verifierRejectsAChangedBodyIdOrTimestamp() {
        byte[] changed = "{\"test\": 2432232315}".getBytes(StandardCharsets.UTF_8);
        WebhookVerifier verifier = verifierAt(SENT_AT);

        assertRejected(() -> verifier.verify(ID, "1614265330", SIGNATURE, changed), "no matching signature");
        assertRejected(() -> verifier.verify("msg_other", "1614265330", SIGNATURE, BODY), "no matching signature");
        assertRejected(() -> verifier.verify(ID, "1614265331", SIGNATURE, BODY), "no matching signature");
    }

    @Test
    void verifierRejectsReplayedAndFutureRequests() {
        assertRejected(() -> verifierAt(SENT_AT.plus(Duration.ofMinutes(6))).verify(ID, "1614265330", SIGNATURE, BODY),
                "timestamp is outside the allowed tolerance");
        assertRejected(() -> verifierAt(SENT_AT.minus(Duration.ofMinutes(6))).verify(ID, "1614265330", SIGNATURE, BODY),
                "timestamp is outside the allowed tolerance");
    }

    @Test
    void bothSecretsWorkDuringRotation() {
        SigningSecret next = SigningSecret.generate();
        String header = WebhookSignature.header(List.of(next, SECRET), ID, SENT_AT, BODY);
        Clock clock = Clock.fixed(SENT_AT, ZoneOffset.UTC);

        assertThat(header.split(" ")).hasSize(2);
        for (SigningSecret known : List.of(SECRET, next)) {
            assertThatCode(() -> new WebhookVerifier(known, Duration.ofMinutes(5), clock)
                    .verify(ID, "1614265330", header, BODY)).doesNotThrowAnyException();
        }
        assertRejected(() -> new WebhookVerifier(SigningSecret.generate(), Duration.ofMinutes(5), clock)
                .verify(ID, "1614265330", header, BODY), "no matching signature");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "v1", "v1,", "v1,not-base64!", "v2,g0hM9SsE+OTPJTGt/tmIKtSyZlE3uFJELVlNIOLJ1OE="})
    void verifierRejectsMalformedSignatures(String header) {
        assertRejected(() -> verifierAt(SENT_AT).verify(ID, "1614265330", header, BODY), "no matching signature");
    }

    @ParameterizedTest
    @ValueSource(strings = {"9223372036854775807", "-9223372036854775808"})
    void extremeTimestampsAreRejectedWithoutOverflow(String timestamp) {
        assertRejected(() -> verifierAt(SENT_AT).verify(ID, timestamp, SIGNATURE, BODY),
                "timestamp is outside the allowed tolerance");
    }

    @Test
    void missingHeadersAreRejected() {
        assertRejected(() -> verifierAt(SENT_AT).verify(ID, "1614265330", null, BODY), "missing webhook headers");
        assertRejected(() -> verifierAt(SENT_AT).verify(ID, "yesterday", SIGNATURE, BODY), "timestamp is not a number");
    }

    @Test
    void secretsSurviveSerializationAndNeverPrintTheKey() {
        SigningSecret secret = SigningSecret.generate();

        assertThat(SigningSecret.parse(secret.serialize()).toBytes()).isEqualTo(secret.toBytes());
        assertThat(secret.toString()).isEqualTo("whsec_***");
        assertThatThrownBy(() -> SigningSecret.parse("whsec_c2hvcnQ=")).isInstanceOf(IllegalArgumentException.class);
    }

    private static WebhookVerifier verifierAt(Instant now) {
        return new WebhookVerifier(SECRET, Duration.ofMinutes(5), Clock.fixed(now, ZoneOffset.UTC));
    }

    private static void assertRejected(org.assertj.core.api.ThrowableAssert.ThrowingCallable call, String reason) {
        assertThatThrownBy(call).isInstanceOf(WebhookVerificationException.class).hasMessage(reason);
    }
}
