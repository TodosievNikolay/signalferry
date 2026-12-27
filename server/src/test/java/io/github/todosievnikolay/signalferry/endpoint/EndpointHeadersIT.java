package io.github.todosievnikolay.signalferry.endpoint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.awaitility.Awaitility.await;

import com.sun.net.httpserver.Headers;
import io.github.todosievnikolay.signalferry.signature.SigningSecret;
import io.github.todosievnikolay.signalferry.signature.WebhookVerifier;
import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.Receiver;
import io.github.todosievnikolay.signalferry.support.ServerTest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Headers that somebody has chosen, from the API call to a real HTTP receiver. */
@ServerTest
class EndpointHeadersIT {

    private static final String ENDPOINTS = "/v1/consumers/shop/endpoints";
    private static final String KEY = "Bearer very/secret-key";

    @LocalServerPort
    private int port;
    @Autowired
    private JdbcClient jdbc;
    private final Receiver receiver = new Receiver();
    private final List<Headers> received = new CopyOnWriteArrayList<>();
    private Api api;

    @BeforeEach
    void createTenant() {
        api = Api.newTenant(port);
        api.createConsumer("shop");
        receiver.behave((exchange, number) -> {
            received.add(exchange.getRequestHeaders());
            exchange.sendResponseHeaders(200, -1);
        });
    }

    @AfterEach
    void close() {
        receiver.close();
    }

    private Api.Response create(String url, String headers) {
        return api.post(ENDPOINTS, "{\"url\":\"" + url + "\",\"headers\":" + headers + "}");
    }

    private static String path(JsonNode created) {
        return ENDPOINTS + "/" + created.at("/endpoint/id").asString();
    }

    private static List<String> names(JsonNode endpoint) {
        return endpoint.get("headerNames").valueStream().map(JsonNode::asString).toList();
    }

    private Headers next(UUID message) {
        await().atMost(Duration.ofSeconds(8)).pollInterval(Duration.ofMillis(30))
                .until(() -> api.deliveryOf(message).get("status").asString().equals("SUCCEEDED"));
        return received.getLast();
    }

    @Test
    void everyRequestCarriesTheHeadersInAdditionToTheSignature() {
        JsonNode created = Api.expect(201, create(receiver.url(), "{\"Authorization\":\"" + KEY + "\",\"X-Shop\":\"42\"}")).json();

        UUID message = api.send("shop", "order.paid", "{}");

        Headers headers = next(message);
        assertThat(headers.get("Authorization")).containsExactly(KEY);
        assertThat(headers.get("X-Shop")).containsExactly("42");
        assertThat(headers.get("Content-Type")).containsExactly("application/json; charset=UTF-8");
        Receiver.Request request = receiver.requests().getFirst();
        assertThat(request.id()).isEqualTo(message.toString());
        assertThatCode(() -> new WebhookVerifier(SigningSecret.parse(created.get("secret").asString()))
                .verify(request.id(), request.timestamp(), request.signature(), request.body())).doesNotThrowAnyException();

        Api.expect(202, api.post(path(created) + "/test", null));
        await().atMost(Duration.ofSeconds(8)).until(() -> received.size() == 2);
        assertThat(received.getLast().get("Authorization")).as("a test shows whether the key is right").containsExactly(KEY);
    }

    @Test
    void theApiChangesOneHeaderAtATimeAndNeverShowsAValue() {
        JsonNode created = Api.expect(201, create(receiver.url(), "{\"x-shop\":\"42\",\"Authorization\":\"" + KEY + "\"}")).json();
        String path = path(created);
        assertThat(names(created.get("endpoint"))).containsExactly("Authorization", "x-shop");

        assertThat(names(Api.expect(200, api.patch(path, "{\"description\":\"new\"}")).json())).containsExactly("Authorization", "x-shop");
        assertThat(names(Api.expect(200, api.patch(path, "{\"headers\":{\"X-Shop\":\"43\",\"X-New\":\"n\",\"X-Nothing\":null}}")).json()))
                .as("capital letters make no difference").containsExactly("Authorization", "X-New", "X-Shop");
        Headers headers = next(api.send("shop", "a.b", "{}"));
        assertThat(headers.get("X-Shop")).containsExactly("43");
        assertThat(headers.get("Authorization")).containsExactly(KEY);

        assertThat(names(Api.expect(200, api.patch(path, "{\"headers\":{\"authorization\":null}}")).json())).containsExactly("X-New", "X-Shop");
        assertThat(next(api.send("shop", "a.b", "{}")).containsKey("Authorization")).isFalse();
        assertThat(created.toString() + api.get(path).text() + api.get(ENDPOINTS).text() + api.get("/v1/activity").text())
                .contains("Authorization").doesNotContain("very/secret-key");

        assertThat(names(Api.expect(200, api.patch(path, "{\"headers\":{\"X-New\":null,\"X-Shop\":null}}")).json())).isEmpty();
        assertThat(names(Api.expect(201, api.post(ENDPOINTS, "{\"url\":\"" + receiver.url() + "\"}")).json().get("endpoint"))).isEmpty();
    }

    @Test
    void theHeadersDoNotFollowToAnotherServer() {
        String path = path(Api.expect(201, create("https://example.com/hooks", "{\"Authorization\":\"" + KEY + "\",\"X-Shop\":\"42\"}")).json());

        Api.Response refused = api.patch(path, "{\"url\":\"" + receiver.url() + "\",\"headers\":{\"x-shop\":\"42\"}}");

        assertThat(Api.expect(400, refused).json().get("detail").asString())
                .isEqualTo("the headers of an endpoint do not move to a new URL by themselves; give the value again, or null to remove it: Authorization");
        assertThat(api.get(path).json().get("url").asString()).isEqualTo("https://example.com/hooks");
        // the same URL is no change
        Api.expect(200, api.patch(path, "{\"url\":\"https://example.com/hooks\"}"));

        assertThat(names(Api.expect(200, api.patch(path, "{\"url\":\"" + receiver.url()
                + "\",\"headers\":{\"x-shop\":\"43\",\"authorization\":null}}")).json())).containsExactly("x-shop");
        assertThat(next(api.send("shop", "a.b", "{}")).get("X-Shop")).containsExactly("43");
    }

    @Test
    void whatCannotWorkIsRefusedWithoutRepeatingTheValue() {
        String path = path(Api.expect(201, create(receiver.url(), "{}")).json());
        String many = String.join(",", IntStream.range(0, 11).mapToObj(i -> "\"X-" + i + "\":\"v\"").toList());

        for (String[] wrong : new String[][] {
                {"{\"Webhook-Signature\":\"very-secret\"}", "SignalFerry sets the header Webhook-Signature itself"},
                {"{\"SignalFerry-Attempt\":\"very-secret\"}", "SignalFerry sets the header SignalFerry-Attempt itself"},
                {"{\"content-length\":\"very-secret\"}", "SignalFerry sets the header content-length itself"},
                {"{\"X Key\":\"very-secret\"}", "the name of a header consists of letters, digits, hyphens, dots and underscores, 100 at most"},
                {"{\"X-Key\":\"very-secret\\r\\nHost: internal\"}",
                        "the value of X-Key needs 1 to 2000 characters of ASCII, without line breaks and without spaces at the ends"},
                {"{\"X-Key\":\"\"}", "the value of X-Key needs 1 to 2000 characters of ASCII, without line breaks and without spaces at the ends"},
                {"{\"X-Key\":\"very-secret\",\"x-key\":\"b\"}", "the header x-key is there twice"},
                {"{" + many + "}", "an endpoint can have 10 headers of its own at most"}}) {
            for (Api.Response refused : List.of(create(receiver.url(), wrong[0]), api.patch(path, "{\"headers\":" + wrong[0] + "}"))) {
                assertThat(Api.expect(400, refused).json().get("detail").asString()).isEqualTo(wrong[1]);
                assertThat(refused.text()).doesNotContain("very-secret");
            }
        }
        assertThat(Api.expect(400, api.patch(path, "{\"headers\":{\"X-Key\":{\"very-secret\":1}}}")).text()).doesNotContain("very-secret");
        assertThat(names(api.get(path).json())).isEmpty();
    }

    @Test
    void theValuesAreEncryptedAndAnAnswerThatRepeatsThemIsCleaned() {
        receiver.behave((exchange, number) -> {
            // as servers for tests do, and the way some libraries write JSON
            byte[] answer = JsonMapper.builder().build().writeValueAsString(exchange.getRequestHeaders()).replace("/", "\\/")
                    .getBytes(StandardCharsets.UTF_8);
            exchange.sendResponseHeaders(200, answer.length);
            exchange.getResponseBody().write(answer);
        });
        String path = path(Api.expect(201, create(receiver.url(), "{\"Authorization\":\"" + KEY + "\"}")).json());

        UUID message = api.send("shop", "a.b", "{}");
        await().atMost(Duration.ofSeconds(8)).until(() -> api.deliveryOf(message).get("status").asString().equals("SUCCEEDED"));

        String delivery = api.get("/v1/deliveries/" + api.deliveryOf(message).get("id").asString()).text();
        assertThat(delivery).contains("Bearer …").doesNotContain("secret-key");
        UUID id = UUID.fromString(path.substring(path.lastIndexOf('/') + 1));
        String row = jdbc.sql("select endpoint::text || encode(headers, 'escape') from endpoint where id = :id").param("id", id)
                .query(String.class).single();
        assertThat(row).contains("Authorization").doesNotContain("secret-key");
    }
}
