package io.github.todosievnikolay.signalferry.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.awaitility.Awaitility.await;

import com.sun.net.httpserver.HttpExchange;
import io.github.todosievnikolay.signalferry.signature.SigningSecret;
import io.github.todosievnikolay.signalferry.signature.WebhookVerifier;
import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.Receiver;
import io.github.todosievnikolay.signalferry.support.ServerTest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Endpoints that get a body of their own, from the API call to a real HTTP receiver. */
@ServerTest
class DeliveryTemplateIT {

    private static final String ENDPOINTS = "/v1/consumers/shop/endpoints";
    private static final JsonMapper JSON = JsonMapper.builder().build();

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

    private JsonNode create(String template) {
        return Api.expect(201, api.post(ENDPOINTS, "{\"url\":\"" + receiver.url() + "\",\"template\":" + template + "}")).json();
    }

    private static String id(JsonNode created) {
        return created.at("/endpoint/id").asString();
    }

    private JsonNode awaitStatus(UUID message, String status) {
        return await().atMost(Duration.ofSeconds(8)).pollInterval(Duration.ofMillis(30))
                .until(() -> api.deliveryOf(message), delivery -> delivery.get("status").asString().equals(status));
    }

    private List<String> bodies() {
        return receiver.requests().stream().map(request -> new String(request.body(), StandardCharsets.UTF_8)).toList();
    }

    @Test
    void theReceiverGetsTheBodyOfTheTemplate() {
        String secret = create("""
                {"text": "Order {{ data.id }}: {{ data.total }} EUR", "key": "{{ id }}", "data": "{{ data }}"}""").get("secret").asString();

        UUID message = api.send("shop", "order.paid", "{\"id\":17,\"total\":49.90,\"name\":\"Zoë 😀\"}");

        awaitStatus(message, "SUCCEEDED");
        assertThat(bodies()).containsExactly("{\"text\":\"Order 17: 49.90 EUR\",\"key\":\"" + message
                + "\",\"data\":{\"id\":17,\"total\":49.90,\"name\":\"Zoë 😀\"}}");
        Receiver.Request request = receiver.requests().getFirst();
        assertThatCode(() -> new WebhookVerifier(SigningSecret.parse(secret))
                .verify(request.id(), request.timestamp(), request.signature(), request.body())).doesNotThrowAnyException();
        assertThat(api.get("/v1/messages/" + message).text()).as("the event itself stays as it is").doesNotContain("Order 17");
    }

    @Test
    void aCorrectedTemplateIsUsedForTheNextAttempt() {
        String endpoint = id(create("{\"txt\": \"{{ data.id }}\"}"));
        receiver.behave((HttpExchange exchange, int number) -> Receiver.status(
                new String(receiver.requests().getLast().body(), StandardCharsets.UTF_8).contains("\"text\"") ? 200 : 400).answer(exchange, number));

        UUID message = api.send("shop", "a.b", "{\"id\":1}");
        await().atMost(Duration.ofSeconds(8)).until(() -> !receiver.requests().isEmpty());
        Api.expect(200, api.patch(ENDPOINTS + "/" + endpoint, "{\"template\":{\"text\":\"{{ data.id }}\"}}"));

        awaitStatus(message, "SUCCEEDED");
        assertThat(bodies()).startsWith("{\"txt\":1}").endsWith("{\"text\":1}");
    }

    @Test
    void aTemplateThatMakesTooMuchIsNotTheFaultOfTheReceiver() {
        String endpoint = id(create("[" + "\"{{ data }}\",".repeat(8) + "1]"));

        UUID message = api.send("shop", "a.b", "\"" + "x".repeat(15_000) + "\"");

        JsonNode failed = awaitStatus(message, "FAILED");
        assertThat(failed.get("lastError").asString()).matches("the template makes more than 7[0-9] KB of this event");
        assertThat(failed.get("lastStatusCode").isNull()).isTrue();
        assertThat(api.get("/v1/deliveries/" + failed.get("id").asString()).json().get("attempts").valueStream()
                .map(attempt -> attempt.get("outcome").asString())).hasSize(4).containsOnly("TEMPLATE_FAILED");
        assertThat(receiver.requests()).isEmpty();
        assertThat(api.get(ENDPOINTS + "/" + endpoint).json().at("/health/consecutiveFailures").asInt()).isZero();

        Api.expect(200, api.patch(ENDPOINTS + "/" + endpoint, "{\"template\":null}"));
        Api.expect(202, api.post("/v1/deliveries/" + failed.get("id").asString() + "/retry", null));
        awaitStatus(message, "SUCCEEDED");
        assertThat(bodies()).singleElement().asString().startsWith("{\"type\":\"a.b\"");
    }

    @Test
    void aTestLooksLikeARealEventToTheTemplate() {
        String endpoint = id(create("{\"text\": \"{{ type }} {{ data.message }}\", \"test\": \"{{ test }}\"}"));

        Api.expect(202, api.post(ENDPOINTS + "/" + endpoint + "/test", null));
        api.send("shop", "a.b", "{\"message\":\"hello\"}");

        await().atMost(Duration.ofSeconds(8)).until(() -> receiver.requests().size() == 2);
        assertThat(bodies()).containsExactlyInAnyOrder(
                "{\"text\":\"signalferry.test This is a test event from SignalFerry.\",\"test\":true}",
                "{\"text\":\"a.b hello\",\"test\":false}");
    }

    @Test
    void theApiKeepsTheTemplateUntilItIsChanged() {
        JsonNode template = JSON.readTree("{\"b\": \"{{ data.b }}\", \"a\": [1.50, null]}");
        String path = ENDPOINTS + "/" + id(create(template.toString()));

        assertThat(api.get(path).json().get("template")).isEqualTo(template);
        assertThat(api.patch(path, "{\"description\":\"new\"}").json().get("template")).isEqualTo(template);
        assertThat(api.get(ENDPOINTS).json().at("/data/0/template")).isEqualTo(template);
        assertThat(api.patch(path, "{\"template\":\"{{ data }}\"}").json().get("template").asString()).isEqualTo("{{ data }}");
        assertThat(api.patch(path, "{\"template\":null}").json().get("template").isNull()).isTrue();
        assertThat(id(Api.expect(201, api.post(ENDPOINTS, "{\"url\":\"" + receiver.url() + "\"}")).json())).isNotEmpty();
        assertThat(api.get(ENDPOINTS).json().get("data").valueStream()).hasSize(2).allMatch(endpoint -> endpoint.get("template").isNull());
    }

    @Test
    void theApiRefusesATemplateThatCannotWork() {
        String path = ENDPOINTS + "/" + id(create("{}"));

        for (Api.Response refused : List.of(
                api.post(ENDPOINTS, "{\"url\":\"" + receiver.url() + "\",\"template\":{\"a\":\"{{ order.id }}\"}}"),
                api.patch(path, "{\"template\":{\"a\":\"{{ order.id }}\"}}"))) {
            assertThat(Api.expect(400, refused).json().get("detail").asString()).isEqualTo(
                    "\"{{ order.id }}\" is not understood: a path starts with data, type, timestamp, id or test");
        }
        assertThat(Api.expect(400, api.patch(path, "{\"template\":\"" + "x".repeat(10_000) + "\"}")).text())
                .contains("the template is longer than 10000 characters");
        assertThat(api.get(ENDPOINTS).json().get("data")).hasSize(1);
        assertThat(api.get(path).json().get("template").toString()).isEqualTo("{}");
    }
}
