package io.github.todosievnikolay.signalferry.api;

import static io.github.todosievnikolay.signalferry.support.Api.expect;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.ServerTest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

/** The dispatcher is off, so deliveries stay exactly as the API created them. */
@ServerTest
@TestPropertySource(properties = "signalferry.dispatcher.enabled=false")
class ApiIT {

    private static final String URL = "https://example.com/hook";

    @LocalServerPort
    private int port;
    @Autowired
    private JdbcClient jdbc;
    private Api api;

    @BeforeEach
    void createTenant() {
        api = Api.newTenant(port);
        api.createConsumer("shop-1");
    }

    @ParameterizedTest
    @ValueSource(strings = {"/v1/consumers", "/v1/deliveries", "/v1/api-keys", "/actuator/prometheus"})
    void everythingNeedsAToken(String path) {
        assertThat(new Api(port, null).get(path).status()).isEqualTo(401);
        assertThat(new Api(port, "sf_wrong").get(path).status()).isEqualTo(401);
    }

    @Test
    void theTwoKindsOfTokensAreNotInterchangeable() {
        assertThat(api.post("/admin/tenants", "{\"name\":\"x\"}").status()).isEqualTo(401);
        assertThat(api.get("/actuator/prometheus").status()).isEqualTo(401);
        assertThat(new Api(port, Api.ADMIN_TOKEN).get("/v1/consumers").status()).isEqualTo(401);
        assertThat(new Api(port, Api.ADMIN_TOKEN).get("/actuator/prometheus").text()).contains("signalferry_queue_due");
    }

    @Test
    void healthAndDocumentationAreOpen() {
        Api anonymous = new Api(port, null);

        assertThat(anonymous.get("/actuator/health").json().get("status").asString()).isEqualTo("UP");
        assertThat(anonymous.get("/v3/api-docs").json().get("paths").propertyNames())
                .contains("/v1/consumers/{consumer}/messages").noneMatch(path -> path.startsWith("/app"));
    }

    @Test
    void anInvalidRequestIsExplainedFieldByField() {
        JsonNode message = expect(400, api.post("/v1/consumers/shop-1/messages", "{\"eventType\":\"not a type\"}",
                Map.of("Idempotency-Key", "x".repeat(201)))).json();

        assertThat(message.get("detail").asString()).isEqualTo("validation failed");
        assertThat(message.get("errors").propertyNames()).containsExactlyInAnyOrder("eventType", "payload", "idempotencyKey");
        assertThat(expect(400, api.get("/v1/deliveries?limit=0")).json().at("/errors/limit").asString()).isNotEmpty();
        assertThat(expect(400, api.put("/v1/consumers/shop-1", "{}")).json().at("/errors/name").asString()).isNotEmpty();
    }

    @Test
    void aTestEventIgnoresTheFilterOfTheEndpoint() {
        Api.CreatedEndpoint endpoint = api.createEndpoint("shop-1", URL, "invoice.paid");
        String path = "/v1/consumers/shop-1/endpoints/" + endpoint.id();

        JsonNode sent = expect(202, api.post(path + "/test", null)).json();

        assertThat(api.deliveryOf(UUID.fromString(sent.get("messageId").asString())).get("id")).isEqualTo(sent.get("deliveryId"));
        assertThat(Api.newTenant(port).post(path + "/test", null).status()).isEqualTo(404);
        expect(200, api.patch(path, "{\"status\":\"PAUSED\"}"));
        assertThat(api.post(path + "/test", null).status()).isEqualTo(409);
    }

    @Test
    void aRevokedKeyStopsWorkingAndAKeyCannotRevokeItself() {
        JsonNode created = expect(201, api.post("/v1/api-keys", "{\"name\":\"ci\"}")).json();
        Api second = new Api(port, created.get("key").asString());
        String id = created.get("id").asString();

        assertThat(second.delete("/v1/api-keys/" + id).status()).isEqualTo(409);
        expect(204, api.delete("/v1/api-keys/" + id));

        assertThat(second.get("/v1/consumers").status()).isEqualTo(401);
        assertThat(api.get("/v1/api-keys").text()).doesNotContain(created.get("key").asString());
    }

    @Test
    void oneTenantCannotSeeOrTouchTheDataOfAnother() {
        Api.CreatedEndpoint endpoint = api.createEndpoint("shop-1", URL);
        UUID message = api.send("shop-1", "a.b", "{}");
        String delivery = api.deliveryOf(message).get("id").asString();
        String endpointPath = "/v1/consumers/shop-1/endpoints/" + endpoint.id();
        Api stranger = Api.newTenant(port);

        // once without such a consumer, once with a consumer of the same name
        for (int round = 0; round < 2; round++) {
            assertThat(Stream.of(
                    stranger.get(endpointPath), stranger.patch(endpointPath, "{\"status\":\"PAUSED\"}"),
                    stranger.delete(endpointPath), stranger.post(endpointPath + "/rotate-secret", "{}"),
                    stranger.post(endpointPath + "/replay-failed", "{\"since\":\"2020-01-01T00:00:00Z\"}"),
                    stranger.get("/v1/messages/" + message), stranger.get("/v1/deliveries/" + delivery),
                    stranger.post("/v1/deliveries/" + delivery + "/retry", "")).map(Api.Response::status))
                    .containsOnly(404);
            stranger.createConsumer("shop-1");
        }

        assertThat(stranger.get("/v1/deliveries?messageId=" + message).json().get("data").isEmpty()).isTrue();
        assertThat(api.get(endpointPath).json().get("status").asString()).isEqualTo("ACTIVE");
    }

    @Test
    void aMessageGoesOnlyToEndpointsThatAskedForIt() {
        api.createEndpoint("shop-1", URL + "?all");
        api.createEndpoint("shop-1", URL + "?exact", "invoice.paid");
        api.createEndpoint("shop-1", URL + "?prefix", "invoice.*");
        api.createEndpoint("shop-1", URL + "?other", "order.*", "invoice.voided");
        api.createConsumer("shop-2");
        api.createEndpoint("shop-2", URL + "?stranger");

        assertThat(deliveries("invoice.paid")).isEqualTo(3);
        assertThat(deliveries("invoice.item.added")).isEqualTo(2);
        assertThat(deliveries("invoice")).isEqualTo(1);
        assertThat(deliveries("invoices.paid")).isEqualTo(1);
    }

    private int deliveries(String eventType) {
        return expect(202, api.post("/v1/consumers/shop-1/messages",
                "{\"eventType\":\"" + eventType + "\",\"payload\":{}}")).json().get("deliveries").asInt();
    }

    @Test
    void anIdempotencyKeyMakesARepeatedCallHarmless() {
        api.createEndpoint("shop-1", URL);
        Map<String, String> key = Map.of("Idempotency-Key", "order-1");
        String body = "{\"eventType\":\"order.created\",\"payload\":{\"n\":1}}";

        Api.Response first = expect(202, api.post("/v1/consumers/shop-1/messages", body, key));
        Api.Response second = expect(202, api.post("/v1/consumers/shop-1/messages", body, key));
        Api.Response different = api.post("/v1/consumers/shop-1/messages", body.replace("1}", "2}"), key);

        assertThat(second.text()).isEqualTo(first.text());
        assertThat(first.raw().headers().firstValue("Idempotent-Replayed")).contains("false");
        assertThat(second.raw().headers().firstValue("Idempotent-Replayed")).contains("true");
        assertThat(different.status()).isEqualTo(409);
        assertThat(api.get("/v1/deliveries").json().get("data").size()).isEqualTo(1);
    }

    @Test
    void anIdempotencyKeyHoldsUnderConcurrentCalls() throws Exception {
        api.createEndpoint("shop-1", URL);
        Callable<String> call = () -> expect(202, api.post("/v1/consumers/shop-1/messages",
                "{\"eventType\":\"order.created\",\"payload\":{}}", Map.of("Idempotency-Key", "same"))).text();

        try (ExecutorService executor = Executors.newCachedThreadPool()) {
            List<Future<String>> answers = executor.invokeAll(Stream.generate(() -> call).limit(30).toList());
            assertThat(answers).extracting(Future::resultNow).hasSize(30).containsOnly(answers.getFirst().get());
        }
        assertThat(api.get("/v1/deliveries").json().get("data").size()).isEqualTo(1);
    }

    @Test
    void thePayloadIsNotChanged() {
        String payload = "{\"z\":1,\"a\":0.1234567890123456789,\"big\":12345678901234567890123,\"text\":\"zażółć 🚀 \\u0000\",\"none\":null}";

        UUID id = api.send("shop-1", "a.b", payload);

        assertThat(api.get("/v1/messages/" + id).text())
                .contains("\"z\":1,\"a\":0.1234567890123456789,\"big\":12345678901234567890123,\"text\":\"zażółć 🚀 \\u0000\",\"none\":null");
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', textBlock = """
            {"payload":{}}
            {"eventType":"a.b"}
            {"eventType":"","payload":{}}
            {"eventType":"a..b","payload":{}}
            {"eventType":"a.*","payload":{}}
            {"eventType":"a b","payload":{}}
            {"eventType":"a.b","payload":
            []""")
    void invalidMessagesAreRejected(String body) {
        assertThat(api.post("/v1/consumers/shop-1/messages", body).status()).isEqualTo(400);
    }

    @Test
    void invalidConsumersAndEndpointsAreRejected() {
        assertThat(api.put("/v1/consumers/has%20space", "{\"name\":\"x\"}").status()).isEqualTo(400);
        assertThat(api.put("/v1/consumers/ok", "{\"name\":\"nul \\u0000\"}").status()).isEqualTo(400);
        assertThat(api.put("/v1/consumers/ok", "{}").status()).isEqualTo(400);
        assertThat(api.post("/v1/consumers/shop-1/endpoints", "{\"url\":\"ftp://example.com\"}").status()).isEqualTo(400);
        assertThat(api.post("/v1/consumers/shop-1/endpoints",
                "{\"url\":\"" + URL + "\",\"eventTypes\":[\"*\"]}").status()).isEqualTo(400);
        assertThat(api.post("/v1/consumers/nobody/endpoints", "{\"url\":\"" + URL + "\"}").status()).isEqualTo(404);
        assertThat(api.post("/v1/consumers/nobody/messages",
                "{\"eventType\":\"a.b\",\"payload\":{}}").status()).isEqualTo(404);
        assertThat(api.get("/v1/deliveries?limit=101").status()).isEqualTo(400);
        assertThat(api.get("/v1/deliveries?status=LOST").status()).isEqualTo(400);
    }

    @Test
    void aBodyThatIsTooLargeIsRejected() {
        String body = "{\"eventType\":\"a.b\",\"payload\":\"" + "x".repeat(25_000) + "\"}";

        assertThat(api.post("/v1/consumers/shop-1/messages", body).status()).isEqualTo(413);
    }

    @Test
    void pagesCoverEverythingOnceNewestFirst() {
        List<UUID> sent = Stream.generate(() -> api.send("shop-1", "a.b", "{}")).limit(7).toList();

        JsonNode first = api.get("/v1/consumers/shop-1/messages?limit=3").json();
        JsonNode second = next(first);
        JsonNode third = next(second);

        assertThat(Stream.of(first, second, third).flatMap(page -> page.get("data").valueStream())
                .map(message -> UUID.fromString(message.get("id").asString()))).containsExactlyElementsOf(sent.reversed());
        assertThat(third.get("nextCursor").isNull()).isTrue();
    }

    private JsonNode next(JsonNode page) {
        return api.get("/v1/consumers/shop-1/messages?limit=3&cursor=" + page.get("nextCursor").asString()).json();
    }

    @Test
    void anEndpointCanBeChangedPausedAndDeleted() {
        Api.CreatedEndpoint endpoint = api.createEndpoint("shop-1", URL, "a.*");
        String path = "/v1/consumers/shop-1/endpoints/" + endpoint.id();

        JsonNode paused = expect(200, api.patch(path, "{\"status\":\"PAUSED\",\"description\":\"main\"}")).json();
        assertThat(paused.get("status").asString()).isEqualTo("PAUSED");
        assertThat(paused.get("description").asString()).isEqualTo("main");
        assertThat(paused.get("url").asString()).isEqualTo(URL);
        assertThat(paused.get("eventTypes").toString()).isEqualTo("[\"a.*\"]");
        assertThat(expect(200, api.patch(path, "{\"eventTypes\":[]}")).json().get("eventTypes").isEmpty()).isTrue();
        assertThat(api.patch(path, "{\"status\":\"DISABLED\"}").status()).isEqualTo(400);
        assertThat(api.patch(path, "{\"url\":\"nonsense\"}").status()).isEqualTo(400);

        api.send("shop-1", "a.b", "{}");
        expect(204, api.delete(path));
        assertThat(api.get(path).status()).isEqualTo(404);
        assertThat(api.get("/v1/deliveries").json().get("data").isEmpty()).isTrue();
    }

    @Test
    void secretsAreNeverStoredOrShownInClearText() {
        Api.CreatedEndpoint endpoint = api.createEndpoint("shop-1", URL);
        byte[] secret = java.util.Base64.getDecoder().decode(endpoint.secret().substring("whsec_".length()));

        byte[] stored = jdbc.sql("select ciphertext from endpoint_secret where endpoint_id = :id")
                .param("id", endpoint.id()).query(byte[].class).single();

        assertThat(java.util.HexFormat.of().formatHex(stored)).doesNotContain(java.util.HexFormat.of().formatHex(secret));
        assertThat(api.get("/v1/consumers/shop-1/endpoints").text()).doesNotContain("whsec_");
    }
}
