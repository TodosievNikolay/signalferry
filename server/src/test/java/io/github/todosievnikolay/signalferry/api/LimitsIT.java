package io.github.todosievnikolay.signalferry.api;

import static io.github.todosievnikolay.signalferry.support.Api.expect;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.ServerTest;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

/** Defaults here: 10,000 messages per second, 1,000 endpoints, 30 days; requests of at most 20 KB. */
@ServerTest
@TestPropertySource(properties = "signalferry.dispatcher.enabled=false")
class LimitsIT {

    private static final String URL = "https://example.com/hook";

    @LocalServerPort
    private int port;
    private Api admin;
    private Api api;
    private String limitsPath;

    @BeforeEach
    void createTenant() {
        admin = new Api(port, Api.ADMIN_TOKEN);
        JsonNode tenant = expect(201, admin.post("/admin/tenants", "{\"name\":\"Acme\"}")).json();
        api = new Api(port, tenant.get("apiKey").asString());
        api.createConsumer("shop");
        limitsPath = "/admin/tenants/" + tenant.get("id").asString() + "/limits";
    }

    @Test
    void theOperatorChangesLimitsAndTheTenantSeesThem() {
        assertThat(api.get("/v1/limits").text())
                .isEqualTo("{\"messagesPerSecond\":10000,\"endpoints\":1000,\"payloadBytes\":20480,\"retentionDays\":30,"
                        + "\"messagesPerMonth\":null,\"softLimit\":false,\"plan\":null}");

        expect(200, admin.put(limitsPath, "{\"messagesPerSecond\":5,\"retentionDays\":90}"));
        assertThat(api.get("/v1/limits").text())
                .isEqualTo("{\"messagesPerSecond\":5,\"endpoints\":1000,\"payloadBytes\":20480,\"retentionDays\":90,"
                        + "\"messagesPerMonth\":null,\"softLimit\":false,\"plan\":null}");

        // a value that is missing goes back to the default
        Api.Response changed = expect(200, admin.put(limitsPath, "{\"endpoints\":7}"));
        assertThat(changed.text())
                .isEqualTo("{\"messagesPerSecond\":10000,\"endpoints\":7,\"payloadBytes\":20480,\"retentionDays\":30,"
                        + "\"messagesPerMonth\":null,\"softLimit\":false,\"plan\":null}")
                .isEqualTo(api.get("/v1/limits").text());
        JsonNode newest = admin.get("/admin/tenants?limit=1").json().at("/data/0");
        assertThat(newest.get("name").asString()).isEqualTo("Acme");
        assertThat(newest.at("/limits/endpoints").asInt()).isEqualTo(7);
    }

    @ParameterizedTest
    @ValueSource(strings = {"{\"messagesPerSecond\":0}", "{\"endpoints\":-1}", "{\"payloadBytes\":0}",
            "{\"retentionDays\":0}", "{\"retentionDays\":100000}", "{\"endpoints\":\"many\"}"})
    void senselessLimitsAreRejected(String body) {
        assertThat(admin.put(limitsPath, body).status()).isEqualTo(400);
    }

    /** This installation has no plans. The operator can still limit one tenant. */
    @Test
    void withoutPlansMessagesAreCountedButNotLimited() {
        assertThat(admin.put(limitsPath.replace("limits", "plan"), "{\"plan\":\"pro\"}").text()).contains("this installation has no plans");
        IntStream.range(0, 4).forEach(i -> expect(202, send()));
        assertThat(api.get("/v1/usage").text()).endsWith("\"messages\":4,\"messagesPerMonth\":null,\"softLimit\":false,\"plan\":null}");

        expect(200, admin.put(limitsPath, "{\"messagesPerMonth\":4}"));

        Api.Response refused = send();
        assertThat(refused.status()).isEqualTo(402);
        assertThat(refused.json().get("detail").asString()).contains("4 messages of this month are used up; new messages are accepted")
                .doesNotContain("plan");
    }

    @Test
    void onlyTheOperatorChangesLimits() {
        assertThat(api.put(limitsPath, "{}").status()).isEqualTo(401);
        assertThat(api.get("/admin/tenants").status()).isEqualTo(401);
        assertThat(admin.put("/admin/tenants/" + UUID.randomUUID() + "/limits", "{}").status()).isEqualTo(404);
    }

    @Test
    void tooManyMessagesAreRefusedForAMoment() {
        String endpoint = "/v1/consumers/shop/endpoints/" + api.createEndpoint("shop", URL).id();
        expect(200, admin.put(limitsPath, "{\"messagesPerSecond\":2}"));

        List<Api.Response> answers = Stream.generate(this::send).limit(30).toList();

        assertThat(answers).extracting(Api.Response::status).containsOnly(202, 429).startsWith(202).endsWith(429);
        long accepted = answers.stream().filter(answer -> answer.status() == 202).count();
        assertThat(accepted).isBetween(20L, 25L);
        assertThat(answers.getLast().raw().headers().firstValue("Retry-After")).hasValue("1");
        assertThat(answers.getLast().json().get("detail").asString()).contains("2 messages per second");
        assertThat(api.post(endpoint + "/test", null).status()).isEqualTo(429);
        // what was refused is not stored
        assertThat(api.get("/v1/deliveries?limit=100").json().get("data").size()).isEqualTo((int) accepted);

        Api other = Api.newTenant(port);
        other.createConsumer("shop");
        other.send("shop", "a.b", "{}");
        await().atMost(Duration.ofSeconds(3)).until(() -> send().status() == 202);
    }

    private Api.Response send() {
        return api.post("/v1/consumers/shop/messages", "{\"eventType\":\"a.b\",\"payload\":{}}");
    }

    @Test
    void thePayloadOfOneMessageIsLimitedInBytes() {
        expect(200, admin.put(limitsPath, "{\"payloadBytes\":12}"));

        api.send("shop", "a.b", "\"" + "x".repeat(10) + "\"");
        api.send("shop", "a.b", "\"" + "ż".repeat(5) + "\"");
        for (String payload : List.of("x".repeat(11), "ż".repeat(6))) {
            Api.Response answer = api.post("/v1/consumers/shop/messages",
                    "{\"eventType\":\"a.b\",\"payload\":\"" + payload + "\"}");
            assertThat(answer.status()).isEqualTo(413);
            assertThat(answer.json().get("detail").asString()).contains("12 bytes");
        }
    }

    @Test
    void theNumberOfEndpointsHoldsUnderConcurrentCalls() throws Exception {
        expect(200, admin.put(limitsPath, "{\"endpoints\":3}"));
        api.createConsumer("shop-2");
        Callable<Integer> create = () -> api.post("/v1/consumers/shop/endpoints", "{\"url\":\"" + URL + "\"}").status();

        try (ExecutorService executor = Executors.newCachedThreadPool()) {
            List<Future<Integer>> answers = executor.invokeAll(Stream.generate(() -> create).limit(12).toList());
            assertThat(answers.stream().map(Future::resultNow).filter(status -> status == 201)).hasSize(3);
            assertThat(answers.stream().map(Future::resultNow).filter(status -> status == 409)).hasSize(9);
        }

        // all consumers of a tenant share the limit, and deleting makes room
        Api.Response refused = api.post("/v1/consumers/shop-2/endpoints", "{\"url\":\"" + URL + "\"}");
        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.json().get("detail").asString()).contains("limit of 3 endpoints");
        String id = api.get("/v1/consumers/shop/endpoints").json().at("/data/0/id").asString();
        expect(204, api.delete("/v1/consumers/shop/endpoints/" + id));
        api.createEndpoint("shop-2", URL);
    }
}
