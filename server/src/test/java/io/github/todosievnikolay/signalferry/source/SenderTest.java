package io.github.todosievnikolay.signalferry.source;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.todosievnikolay.signalferry.signature.SigningSecret;
import io.github.todosievnikolay.signalferry.signature.WebhookSignature;
import io.github.todosievnikolay.signalferry.web.InvalidRequestException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Map;
import java.util.TreeMap;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.jspecify.annotations.Nullable;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.EnumSource;
import org.junit.jupiter.params.provider.ValueSource;
import tools.jackson.databind.json.JsonMapper;

/** The rules of the senders, computed here once more in the way that their documentation describes. */
class SenderTest {

    private static final Instant NOW = Instant.parse("2026-12-26T12:00:00Z");
    private static final Clock CLOCK = Clock.fixed(NOW, ZoneOffset.UTC);
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String SECRET = "a-secret-of-nobody";

    private static Incoming request(String body, @Nullable String secretInAddress, String... namesAndValues) {
        Map<String, String> headers = new TreeMap<>(String.CASE_INSENSITIVE_ORDER);
        for (int i = 0; i < namesAndValues.length; i += 2) {
            headers.put(namesAndValues[i], namesAndValues[i + 1]);
        }
        return new Incoming(headers::get, secretInAddress, body.getBytes(StandardCharsets.UTF_8));
    }

    private static byte[] hmac(String secret, String text) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return mac.doFinal(text.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hex(byte[] bytes) {
        return HexFormat.of().formatHex(bytes);
    }

    private static void accepts(Sender sender, String secret, Incoming request) {
        assertThatCode(() -> sender.verify(request, secret, CLOCK)).doesNotThrowAnyException();
    }

    private static void refuses(Sender sender, String secret, Incoming request, String reason) {
        assertThatThrownBy(() -> sender.verify(request, secret, CLOCK)).isInstanceOf(BadSignatureException.class).hasMessageContaining(reason);
    }

    /** The example with which GitHub lets everybody test an implementation. */
    @Test
    void gitHubAsInItsDocumentation() {
        String secret = "It's a Secret to Everybody";
        String signature = "sha256=757107ea0eb2509fc211221cce984b8a37570b6d7586c22c46f4379c8b043e17";

        accepts(Sender.GITHUB, secret, request("Hello, World!", null, "X-Hub-Signature-256", signature));

        refuses(Sender.GITHUB, secret, request("Hello, World?", null, "X-Hub-Signature-256", signature), "signature is wrong");
        refuses(Sender.GITHUB, "it's a secret", request("Hello, World!", null, "X-Hub-Signature-256", signature), "signature is wrong");
        refuses(Sender.GITHUB, secret, request("Hello, World!", null, "X-Hub-Signature-256", signature.substring(7)), "signature is wrong");
        refuses(Sender.GITHUB, secret, request("Hello, World!", null, "X-Hub-Signature-256", "sha256="), "signature is wrong");
        // what GitHub sends without a secret, and an old and weak kind of signature next to it
        refuses(Sender.GITHUB, secret, request("Hello, World!", null, "X-Hub-Signature", "sha1=0"), "X-Hub-Signature-256");
    }

    private static Incoming stripe(String header) {
        return request("{\"id\":\"evt_1\"}", null, "Stripe-Signature", header);
    }

    private static String stripeSignature(String secret, Instant time) {
        return hex(hmac(secret, time.getEpochSecond() + ".{\"id\":\"evt_1\"}"));
    }

    @Test
    void stripe() {
        String secret = "whsec_stripe-has-its-own-idea-of-this";
        String time = "t=" + NOW.getEpochSecond();
        String right = "v1=" + stripeSignature(secret, NOW);
        String wrong = "v1=" + stripeSignature("whsec_another", NOW);

        accepts(Sender.STRIPE, secret, stripe(time + "," + right));
        accepts(Sender.STRIPE, secret, stripe(time + "," + right + ",v0=" + stripeSignature("test", NOW)));
        // two of them while the secret is replaced
        accepts(Sender.STRIPE, secret, stripe(time + "," + wrong + "," + right));

        refuses(Sender.STRIPE, secret, stripe(time + "," + wrong), "signature is wrong");
        refuses(Sender.STRIPE, secret, stripe(time), "signature is wrong");
        // a weaker version would be a way around the check
        refuses(Sender.STRIPE, secret, stripe(time + "," + right.replace("v1", "v0")), "signature is wrong");
        refuses(Sender.STRIPE, secret, stripe("t=" + (NOW.getEpochSecond() + 1) + "," + right), "signature is wrong");
        refuses(Sender.STRIPE, secret, stripe(right), "no time");
        refuses(Sender.STRIPE, secret, stripe("t=99999999999999999999," + right), "no time");
        refuses(Sender.STRIPE, secret, request("{}", null), "Stripe-Signature");
    }

    @ParameterizedTest
    @CsvSource({"PT-5M, true", "PT5M, true", "PT-5M-1S, false", "PT5M1S, false"})
    void anOldSignatureOfStripeCannotBeUsedAgain(Duration age, boolean accepted) {
        Instant time = NOW.plus(age);
        Incoming request = stripe("t=" + time.getEpochSecond() + ",v1=" + stripeSignature(SECRET, time));

        if (accepted) {
            accepts(Sender.STRIPE, SECRET, request);
        } else {
            refuses(Sender.STRIPE, SECRET, request, "older than five minutes");
        }
    }

    @Test
    void shopify() {
        String signature = Base64.getEncoder().encodeToString(hmac(SECRET, "{\"id\":1}"));

        accepts(Sender.SHOPIFY, SECRET, request("{\"id\":1}", null, "X-Shopify-Hmac-SHA256", signature));

        refuses(Sender.SHOPIFY, SECRET, request("{\"id\":2}", null, "X-Shopify-Hmac-SHA256", signature), "signature is wrong");
        refuses(Sender.SHOPIFY, SECRET, request("{\"id\":1}", null, "X-Shopify-Hmac-SHA256", "%%%"), "signature is wrong");
        refuses(Sender.SHOPIFY, SECRET, request("{\"id\":1}", null), "X-Shopify-Hmac-Sha256");
    }

    @ParameterizedTest
    @ValueSource(strings = {"webhook-", "svix-"})
    void standardWebhooks(String prefix) {
        SigningSecret secret = SigningSecret.generate();
        String body = "{\"type\":\"user.created\"}";
        String signature = WebhookSignature.sign(secret, "msg_1", NOW, body.getBytes(StandardCharsets.UTF_8));
        String time = "" + NOW.getEpochSecond();

        accepts(Sender.STANDARD_WEBHOOKS, secret.serialize(),
                request(body, null, prefix + "id", "msg_1", prefix + "timestamp", time, prefix + "signature", signature));

        refuses(Sender.STANDARD_WEBHOOKS, SigningSecret.generate().serialize(),
                request(body, null, prefix + "id", "msg_1", prefix + "timestamp", time, prefix + "signature", signature), "signature is wrong");
        refuses(Sender.STANDARD_WEBHOOKS, secret.serialize(),
                request(body, null, prefix + "id", "msg_2", prefix + "timestamp", time, prefix + "signature", signature), "signature is wrong");
        refuses(Sender.STANDARD_WEBHOOKS, secret.serialize(),
                request(body, null, prefix + "id", "msg_1", prefix + "timestamp", "1", prefix + "signature", signature), "tolerance");
        refuses(Sender.STANDARD_WEBHOOKS, secret.serialize(), request(body, null, prefix + "signature", signature), "missing webhook headers");
    }

    @Test
    void otherProgramsHaveTheSecretInTheirAddress() {
        accepts(Sender.OTHER, SECRET, request("{}", SECRET));

        refuses(Sender.OTHER, SECRET, request("{}", null), "missing or wrong");
        refuses(Sender.OTHER, SECRET, request("{}", SECRET + "x"), "missing or wrong");
    }

    @ParameterizedTest
    @EnumSource(Sender.class)
    void nobodyIsBelievedWithoutASignature(Sender sender) {
        String secret = sender == Sender.STANDARD_WEBHOOKS ? SigningSecret.generate().serialize() : SECRET;

        assertThatThrownBy(() -> sender.verify(request("{}", null), secret, CLOCK)).isInstanceOf(BadSignatureException.class);
        // the secret in the address is only for programs that cannot do better
        if (sender != Sender.OTHER) {
            assertThatThrownBy(() -> sender.verify(request("{}", secret), secret, CLOCK)).isInstanceOf(BadSignatureException.class);
        }
    }

    private static String event(Sender sender, String body, String... headers) {
        Incoming request = request(body, null, headers);
        return sender.type(request, JSON.readTree(body)) + " " + sender.id(request, JSON.readTree(body));
    }

    @Test
    void everySenderHasAnotherPlaceForTheNameAndTheId() {
        assertThat(event(Sender.GITHUB, "{\"action\":\"opened\"}", "X-GitHub-Event", "pull_request", "X-GitHub-Delivery", "72d3162e"))
                .isEqualTo("pull_request.opened 72d3162e");
        assertThat(event(Sender.GITHUB, "{\"ref\":\"refs/heads/main\"}", "X-GitHub-Event", "push", "X-GitHub-Delivery", "72d3162e"))
                .isEqualTo("push 72d3162e");
        assertThat(event(Sender.STRIPE, "{\"id\":\"evt_1\",\"type\":\"invoice.paid\"}")).isEqualTo("invoice.paid evt_1");
        assertThat(event(Sender.SHOPIFY, "{\"id\":7}", "X-Shopify-Topic", "products/update", "X-Shopify-Webhook-Id", "b54557e4"))
                .isEqualTo("products/update b54557e4");
        assertThat(event(Sender.STANDARD_WEBHOOKS, "{\"type\":\"user.created\"}", "webhook-id", "msg_1")).isEqualTo("user.created msg_1");
        assertThat(event(Sender.OTHER, "{\"type\":\"backup.done\"}", "Idempotency-Key", "night-17")).isEqualTo("backup.done night-17");
        assertThat(event(Sender.OTHER, "{\"event\":\"backup.done\"}")).isEqualTo("backup.done null");
    }

    @ParameterizedTest
    @EnumSource(Sender.class)
    void nothingBreaksIfTheyAreMissing(Sender sender) {
        for (String body : new String[] {"{}", "[]", "1", "null", "{\"type\":{},\"id\":7,\"action\":null,\"event\":\"\"}"}) {
            assertThat(event(sender, body)).as(body).isEqualTo("null null");
        }
    }

    @ParameterizedTest
    @CsvSource(nullValues = "-", value = {
            "pull_request.opened, src.pull_request.opened", "products/update, src.products.update", "a::b, src.a.b",
            "Order placed!, src.Order_placed_", "..a..b.., src.a.b", "été, src._t_", "-, src.event", "'', src.event", "/, src.event"})
    void namesBecomeEventTypes(@Nullable String name, String expected) {
        assertThat(SourceReceiver.eventType("src", name)).isEqualTo(expected);
    }

    @Test
    void aLongNameIsCutAndStaysValid() {
        assertThat(SourceReceiver.eventType("src", "a".repeat(500))).hasSize(200);
        assertThat(SourceReceiver.eventType("src", "a".repeat(195) + ".b")).isEqualTo("src." + "a".repeat(195));
    }

    @Test
    void aSecretThatCannotBeRightIsNoticedAtOnce() {
        Sender.STRIPE.checkSecret("whsec_1234567890");
        Sender.SHOPIFY.checkSecret("0123456789abcdef");
        Sender.STANDARD_WEBHOOKS.checkSecret(SigningSecret.generate().serialize());

        // the key of the API is right next to it
        assertThatThrownBy(() -> Sender.STRIPE.checkSecret("sk_test_1234567890")).isInstanceOf(InvalidRequestException.class);
        assertThatThrownBy(() -> Sender.STANDARD_WEBHOOKS.checkSecret("whsec_too-short")).isInstanceOf(InvalidRequestException.class);
        for (String wrong : new String[] {"", "short", "with a space in it", "x".repeat(201), "geheim-für-alle"}) {
            assertThatThrownBy(() -> Sender.SHOPIFY.checkSecret(wrong)).as(wrong).isInstanceOf(InvalidRequestException.class);
        }
    }
}
