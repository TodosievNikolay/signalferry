package io.github.todosievnikolay.signalferry.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.awaitility.Awaitility.await;

import io.github.todosievnikolay.signalferry.signature.SigningSecret;
import io.github.todosievnikolay.signalferry.signature.WebhookVerifier;
import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.Receiver;
import io.github.todosievnikolay.signalferry.support.ServerTest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;

/** The whole way from the API call to a real HTTP receiver. */
@ServerTest
class DeliveryFlowIT {

    private static final Duration SOON = Duration.ofSeconds(8);

    @LocalServerPort
    private int port;
    private final Receiver receiver = new Receiver();
    private Api api;

    @BeforeEach
    void createTenant() {
        api = Api.newTenant(port);
        api.createConsumer("shop");
    }

    @AfterEach
    void close() {
        receiver.close();
    }

    @Test
    void aWebhookArrivesOnceWithAValidSignature() {
        Api.CreatedEndpoint endpoint = api.createEndpoint("shop", receiver.url());

        UUID message = api.send("shop", "order.created", "{\"total\":49.90}");

        JsonNode delivery = awaitStatus(message, "SUCCEEDED");
        assertThat(delivery.get("attempts").asInt()).isEqualTo(1);
        assertThat(receiver.requests()).singleElement().satisfies(request -> {
            assertThat(request.id()).isEqualTo(message.toString());
            assertThat(new String(request.body(), StandardCharsets.UTF_8))
                    .startsWith("{\"type\":\"order.created\",\"timestamp\":\"").endsWith("\"data\":{\"total\":49.90}}");
            assertVerifies(endpoint.secret(), request);
        });
    }

    @Test
    void aFailingReceiverGetsRetriesWithTheSameIdAndBody() {
        api.createEndpoint("shop", receiver.url());
        receiver.behave((exchange, number) -> Receiver.status(number < 3 ? 500 : 204).answer(exchange, number));

        UUID message = api.send("shop", "a.b", "{}");

        JsonNode delivery = awaitStatus(message, "SUCCEEDED");
        JsonNode attempts = api.get("/v1/deliveries/" + delivery.get("id").asString()).json().get("attempts");
        assertThat(attempts.valueStream().map(attempt -> attempt.get("statusCode").asInt())).containsExactly(500, 500, 204);
        assertThat(receiver.requests()).hasSize(3).extracting(Receiver.Request::id).containsOnly(message.toString());
        assertThat(receiver.requests()).extracting(Receiver.Request::body).containsOnly(receiver.requests().getFirst().body());
        assertThat(receiver.requests()).extracting(Receiver.Request::attempt).containsExactly("1", "2", "3");
    }

    @Test
    void afterTheLastAttemptTheDeliveryFailsAndCanBeReplayed() {
        Instant before = Instant.now().minusSeconds(1);
        Api.CreatedEndpoint endpoint = api.createEndpoint("shop", receiver.url());
        receiver.behave(Receiver.status(500));
        UUID message = api.send("shop", "a.b", "{}");

        JsonNode failed = awaitStatus(message, "FAILED");
        assertThat(failed.get("attempts").asInt()).isEqualTo(4);
        assertThat(failed.get("lastStatusCode").asInt()).isEqualTo(500);

        receiver.behave(Receiver.status(200));
        JsonNode replay = Api.expect(202, api.post("/v1/consumers/shop/endpoints/" + endpoint.id() + "/replay-failed",
                "{\"since\":\"" + before + "\"}")).json();
        assertThat(replay.get("replayed").asInt()).isEqualTo(1);
        assertThat(awaitStatus(message, "SUCCEEDED").get("attempts").asInt()).isEqualTo(5);
    }

    @Test
    void aHangingReceiverDoesNotDelayTheOthers() {
        try (Receiver hanging = new Receiver().behave((exchange, number) -> Thread.sleep(10_000))) {
            api.createEndpoint("shop", hanging.url(), "slow.*");
            api.createEndpoint("shop", receiver.url(), "fast.*");
            for (int i = 0; i < 40; i++) {
                api.send("shop", "slow.event", "{}");
            }
            await().atMost(SOON).until(() -> !hanging.requests().isEmpty());

            long start = System.nanoTime();
            for (int i = 0; i < 20; i++) {
                api.send("shop", "fast.event", "{}");
            }
            await().atMost(SOON).pollInterval(Duration.ofMillis(10)).until(() -> receiver.requests().size() == 20);

            // one timeout of the hanging receiver alone takes a second
            assertThat(Duration.ofNanos(System.nanoTime() - start)).isLessThan(Duration.ofSeconds(1));
        }
    }

    @Test
    void duringARotationBothSecretsAreValid() {
        Api.CreatedEndpoint endpoint = api.createEndpoint("shop", receiver.url());
        String path = "/v1/consumers/shop/endpoints/" + endpoint.id() + "/rotate-secret";
        String second = api.post(path, "{\"overlapHours\":1}").json().get("secret").asString();

        awaitStatus(api.send("shop", "a.b", "{}"), "SUCCEEDED");
        assertVerifies(endpoint.secret(), receiver.requests().getFirst());
        assertVerifies(second, receiver.requests().getFirst());

        // no overlap: the leaked secret must stop working at once
        String third = api.post(path, "{\"overlapHours\":0}").json().get("secret").asString();
        awaitStatus(api.send("shop", "a.b", "{}"), "SUCCEEDED");
        assertThat(receiver.requests().getLast().signature().split(" ")).hasSize(1);
        assertVerifies(third, receiver.requests().getLast());
    }

    @Test
    void nothingIsLostWithAnUnreliableReceiver() {
        api.createEndpoint("shop", receiver.url());
        // the first attempt fails for about every fourth message
        receiver.behave((exchange, number) -> {
            boolean firstAttempt = "1".equals(exchange.getRequestHeaders().getFirst("signalferry-attempt"));
            Receiver.status(firstAttempt && number % 4 == 0 ? 503 : 200).answer(exchange, number);
        });
        Set<String> sent = new HashSet<>();
        for (int i = 0; i < 200; i++) {
            sent.add(api.send("shop", "a.b", "{\"n\":" + i + "}").toString());
        }

        await().atMost(Duration.ofSeconds(20)).until(() ->
                api.get("/v1/deliveries?status=PENDING").json().get("data").isEmpty());

        assertThat(api.get("/v1/deliveries?status=FAILED").json().get("data").isEmpty()).isTrue();
        assertThat(receiver.requests()).extracting(Receiver.Request::id).containsAll(sent);
    }

    private JsonNode awaitStatus(UUID message, String status) {
        return await().atMost(SOON).pollInterval(Duration.ofMillis(30))
                .until(() -> api.deliveryOf(message), delivery -> delivery.get("status").asString().equals(status));
    }

    private static void assertVerifies(String secret, Receiver.Request request) {
        assertThatCode(() -> new WebhookVerifier(SigningSecret.parse(secret))
                .verify(request.id(), request.timestamp(), request.signature(), request.body())).doesNotThrowAnyException();
    }
}
