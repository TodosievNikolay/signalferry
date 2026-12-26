package io.github.todosievnikolay.signalferry.source;

import io.github.todosievnikolay.signalferry.signature.SigningSecret;
import io.github.todosievnikolay.signalferry.signature.WebhookVerificationException;
import io.github.todosievnikolay.signalferry.signature.WebhookVerifier;
import io.github.todosievnikolay.signalferry.web.InvalidRequestException;
import java.nio.charset.StandardCharsets;
import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.time.Clock;
import java.util.Base64;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.jspecify.annotations.Nullable;
import tools.jackson.databind.JsonNode;

/**
 * Who sends. Each of them proves in another way that a request is real, and has another place for the name and the id of
 * an event. The constants are part of the API and of the database, so they stay.
 */
public enum Sender {

    /** <a href="https://docs.github.com/en/webhooks/using-webhooks/validating-webhook-deliveries">Its rules</a> */
    GITHUB("GitHub", "github", true) {
        @Override
        void verify(Incoming request, String secret, Clock clock) {
            compare("sha256=" + HexFormat.of().formatHex(mac(secret, request.body())), request.signature("X-Hub-Signature-256"));
        }

        /** Most events have several actions: a pull request is opened, closed and so on. */
        @Override
        @Nullable String type(Incoming request, JsonNode body) {
            String event = request.header("X-GitHub-Event");
            String action = text(body, "action");
            return event == null || action == null ? event : event + "." + action;
        }

        /** The same when somebody presses "Redeliver". */
        @Override
        @Nullable String id(Incoming request, JsonNode body) {
            return request.header("X-GitHub-Delivery");
        }
    },

    /** <a href="https://docs.stripe.com/webhooks#verify-manually">Its rules</a> */
    STRIPE("Stripe", "stripe", false) {
        @Override
        void checkSecret(String secret) {
            super.checkSecret(secret);
            if (!secret.startsWith(SigningSecret.PREFIX)) {
                throw new InvalidRequestException("the signing secret of Stripe starts with whsec_");
            }
        }

        @Override
        void verify(Incoming request, String secret, Clock clock) {
            String[] parts = request.signature("Stripe-Signature").split(",");
            String time = null;
            for (String part : parts) {
                if (part.startsWith("t=")) {
                    time = part.substring(2);
                }
            }
            if (time == null || !time.matches("\\d{1,12}")) {
                throw new BadSignatureException("the signature has no time");
            }
            if (Math.abs(clock.instant().getEpochSecond() - Long.parseLong(time)) > WebhookVerifier.DEFAULT_TOLERANCE.toSeconds()) {
                throw new BadSignatureException("the signature is older than five minutes, or from the future");
            }
            // while Stripe replaces a secret there is one signature for each
            String expected = "v1=" + HexFormat.of().formatHex(mac(secret, bytes(time + "."), request.body()));
            for (String part : parts) {
                if (same(expected, part)) {
                    return;
                }
            }
            throw wrong();
        }

        @Override
        @Nullable String type(Incoming request, JsonNode body) {
            return text(body, "type");
        }

        @Override
        @Nullable String id(Incoming request, JsonNode body) {
            return text(body, "id");
        }
    },

    /** <a href="https://shopify.dev/docs/apps/build/webhooks/subscribe/https">Its rules</a> */
    SHOPIFY("Shopify", "shopify", false) {
        @Override
        void verify(Incoming request, String secret, Clock clock) {
            compare(Base64.getEncoder().encodeToString(mac(secret, request.body())), request.signature("X-Shopify-Hmac-Sha256"));
        }

        @Override
        @Nullable String type(Incoming request, JsonNode body) {
            return request.header("X-Shopify-Topic");
        }

        @Override
        @Nullable String id(Incoming request, JsonNode body) {
            return request.header("X-Shopify-Webhook-Id");
        }
    },

    /** Everybody who follows <a href="https://www.standardwebhooks.com">this standard</a>, also under the older names of its headers. */
    STANDARD_WEBHOOKS("Standard Webhooks", null, false) {
        @Override
        void checkSecret(String secret) {
            super.checkSecret(secret);
            try {
                SigningSecret.parse(secret);
            } catch (IllegalArgumentException e) {
                throw new InvalidRequestException("a signing secret of Standard Webhooks is whsec_ and then 24 to 64 bytes in base64");
            }
        }

        @Override
        void verify(Incoming request, String secret, Clock clock) {
            try {
                new WebhookVerifier(SigningSecret.parse(secret), WebhookVerifier.DEFAULT_TOLERANCE, clock).verify(id(request),
                        request.header("webhook-timestamp", "svix-timestamp"),
                        request.signature("webhook-signature", "svix-signature"), request.body());
            } catch (WebhookVerificationException e) {
                throw e.getMessage().equals("no matching signature") ? wrong() : new BadSignatureException(e.getMessage());
            }
        }

        @Override
        @Nullable String type(Incoming request, JsonNode body) {
            return text(body, "type");
        }

        @Override
        @Nullable String id(Incoming request, JsonNode body) {
            return id(request);
        }

        private static @Nullable String id(Incoming request) {
            return request.header("webhook-id", "svix-id");
        }
    },

    /** Cannot sign, or does it in a way that nobody here knows. The secret is a part of the address instead. */
    OTHER("Another program", null, true) {
        @Override
        void verify(Incoming request, String secret, Clock clock) {
            if (request.secretInAddress() == null || !same(secret, request.secretInAddress())) {
                throw new BadSignatureException("the secret at the end of the address is missing or wrong");
            }
        }

        @Override
        @Nullable String type(Incoming request, JsonNode body) {
            String type = text(body, "type");
            return type != null ? type : text(body, "event");
        }

        @Override
        @Nullable String id(Incoming request, JsonNode body) {
            return request.header("Idempotency-Key");
        }
    };

    static final int MAX_SECRET = 200;

    private final String label;
    private final @Nullable String usualName;
    private final boolean secretFromUs;

    Sender(String label, @Nullable String usualName, boolean secretFromUs) {
        this.label = label;
        this.usualName = usualName;
        this.secretFromUs = secretFromUs;
    }

    public String label() {
        return label;
    }

    /** What a source is called if nobody says anything else; null if that could be anything. */
    public @Nullable String usualName() {
        return usualName;
    }

    /** Whether SignalFerry creates the secret, or the sender does and shows it only after it knows the address. */
    public boolean secretFromUs() {
        return secretFromUs;
    }

    /** @throws InvalidRequestException if it cannot be a secret of this sender, for example because something else was copied */
    void checkSecret(String secret) {
        if (!secret.matches("[!-~]{8," + MAX_SECRET + "}")) {
            throw new InvalidRequestException("a secret has 8 to " + MAX_SECRET + " letters, digits and signs, without spaces");
        }
    }

    /** @throws BadSignatureException if the request must not be trusted */
    abstract void verify(Incoming request, String secret, Clock clock);

    /** What has happened, in the words of the sender. */
    abstract @Nullable String type(Incoming request, JsonNode body);

    /** Stays the same when the sender repeats the event; null if there is no such thing. */
    abstract @Nullable String id(Incoming request, JsonNode body);

    private static @Nullable String text(JsonNode body, String field) {
        JsonNode value = body.get(field);
        return value != null && value.isString() && !value.asString().isEmpty() ? value.asString() : null;
    }

    private static byte[] mac(String secret, byte[]... parts) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(bytes(secret), "HmacSHA256"));
            for (byte[] part : parts) {
                mac.update(part);
            }
            return mac.doFinal();
        } catch (GeneralSecurityException e) {
            throw new IllegalStateException("HmacSHA256 must be available on every Java platform", e);
        }
    }

    private static void compare(String expected, String actual) {
        if (!same(expected, actual)) {
            throw wrong();
        }
    }

    /** In constant time: an ordinary comparison would reveal how many characters at the beginning were right. */
    private static boolean same(String expected, String actual) {
        return MessageDigest.isEqual(bytes(expected), bytes(actual));
    }

    private static BadSignatureException wrong() {
        return new BadSignatureException("the signature is wrong, so the secret here is probably not the one that the sender uses");
    }

    private static byte[] bytes(String text) {
        return text.getBytes(StandardCharsets.UTF_8);
    }
}
