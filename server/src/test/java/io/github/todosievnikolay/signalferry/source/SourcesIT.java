package io.github.todosievnikolay.signalferry.source;

import static io.github.todosievnikolay.signalferry.support.Api.expect;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.todosievnikolay.signalferry.message.EventCatalogue;
import io.github.todosievnikolay.signalferry.signature.SigningSecret;
import io.github.todosievnikolay.signalferry.signature.WebhookSignature;
import io.github.todosievnikolay.signalferry.signature.WebhookVerifier;
import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.Receiver;
import io.github.todosievnikolay.signalferry.support.ServerTest;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HexFormat;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Stream;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** From the request of GitHub and others to the endpoint of the consumer. The requests here are at most 20 KB. */
@ServerTest
class SourcesIT {

    private static final String SOURCES = "/v1/consumers/shop/sources";
    private static final String PUSH = "{\"ref\":\"refs/heads/main\",\"size\":0.1234567890123456789}";
    private static final String STRIPE_SECRET = "whsec_only-for-this-test";
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @LocalServerPort
    private int port;
    @Autowired
    private JdbcClient jdbc;
    @Autowired
    private EventCatalogue catalogue;
    private UUID tenant;
    private Api api;

    @BeforeEach
    void createTenant() {
        JsonNode created = expect(201, new Api(port, Api.ADMIN_TOKEN).post("/admin/tenants", "{\"name\":\"Acme\"}")).json();
        tenant = UUID.fromString(created.get("id").asString());
        api = new Api(port, created.get("apiKey").asString());
        api.createConsumer("shop");
    }

    @AfterAll
    static void close() {
        HTTP.close();
    }

    private record Created(UUID id, String address, String secret) {
    }

    private Created source(String name, Sender sender) {
        JsonNode json = expect(201, api.post(SOURCES, "{\"name\":\"" + name + "\",\"sender\":\"" + sender + "\"}")).json();
        String url = json.at("/source/url").asString();
        assertThat(url).startsWith("http://localhost:8086/in/");
        return new Created(UUID.fromString(json.at("/source/id").asString()), url.replace("http://localhost:8086", ""),
                json.get("secret").isNull() ? null : json.get("secret").asString());
    }

    private record Answer(int status, String text) {

        String detail() {
            return JSON.readTree(text).get("detail").asString();
        }

        UUID id() {
            return UUID.fromString(JSON.readTree(text).get("id").asString());
        }

        boolean duplicate() {
            return JSON.readTree(text).get("duplicate").asBoolean();
        }
    }

    private Answer send(String address, String body, String... headers) {
        HttpRequest.Builder request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + address))
                .POST(HttpRequest.BodyPublishers.ofString(body));
        if (!List.of(headers).contains("Content-Type")) {
            request.header("Content-Type", "application/json");
        }
        if (headers.length > 0) {
            request.headers(headers);
        }
        try {
            HttpResponse<String> response = HTTP.send(request.build(), HttpResponse.BodyHandlers.ofString());
            return new Answer(response.statusCode(), response.body());
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private static String hmac(String secret, String text) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(text.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private Answer sendLikeGitHub(Created source, String event, String delivery, String body) {
        return send(source.address(), body, "X-GitHub-Event", event, "X-GitHub-Delivery", delivery,
                "X-Hub-Signature-256", "sha256=" + hmac(source.secret(), body));
    }

    private Answer sendLikeStripe(Created source, String body) {
        long now = Instant.now().getEpochSecond();
        return send(source.address(), body, "Stripe-Signature", "t=" + now + ",v1=" + hmac(STRIPE_SECRET, now + "." + body));
    }

    private JsonNode state(Created source) {
        return expect(200, api.get(SOURCES + "/" + source.id())).json();
    }

    private String lastRefusal(Created source) {
        String reason = state(source).at("/lastRefusal/reason").asString();
        // the next one would be noted only after a few seconds
        jdbc.sql("update source set last_refused_at = null, last_refusal = null where id = :id").param("id", source.id()).update();
        return reason;
    }

    private int messages() {
        return api.get("/v1/consumers/shop/messages").json().get("data").size();
    }

    @Test
    void anEventOfGitHubReachesTheEndpointsThatWantIt() {
        try (Receiver receiver = new Receiver()) {
            Api.CreatedEndpoint endpoint = api.createEndpoint("shop", receiver.url(), "github.*");
            api.createEndpoint("shop", "http://127.0.0.1:1/never", "order.*");
            Created source = source("github", Sender.GITHUB);

            Answer answer = sendLikeGitHub(source, "push", "72d3162e-cc78-11e3-81ab-4c9367dc0958", PUSH);

            assertThat(answer.status()).as(answer.text()).isEqualTo(200);
            assertThat(answer.duplicate()).isFalse();
            await().until(() -> !receiver.requests().isEmpty());
            Receiver.Request request = receiver.requests().getFirst();
            // the receiver needs to know only one signature, whoever has sent the event
            new WebhookVerifier(SigningSecret.parse(endpoint.secret())).verify(request.id(), request.timestamp(), request.signature(),
                    request.body());
            assertThat(request.id()).isEqualTo(answer.id().toString());
            assertThat(new String(request.body(), StandardCharsets.UTF_8)).startsWith("{\"type\":\"github.push\",\"timestamp\":\"")
                    .endsWith("\"data\":" + PUSH + "}");
            assertThat(api.deliveryOf(answer.id()).get("endpointId").asString()).isEqualTo(endpoint.id().toString());
            JsonNode state = state(source);
            assertThat(state.at("/lastRefusal").isNull()).isTrue();
            assertThat(Instant.parse(state.get("lastReceivedAt").asString())).isAfter(Instant.now().minusSeconds(30));
            assertThat(api.get("/v1/usage").json().get("messages").asInt()).isEqualTo(1);
        }
    }

    @Test
    void anEndpointCanGetExactlyWhatTheSenderHasSent() {
        try (Receiver receiver = new Receiver()) {
            Api.CreatedEndpoint endpoint = api.createEndpoint("shop", receiver.url());
            expect(200, api.patch("/v1/consumers/shop/endpoints/" + endpoint.id(), "{\"template\":\"{{ data }}\"}"));

            sendLikeGitHub(source("github", Sender.GITHUB), "push", "1", PUSH);

            await().until(() -> !receiver.requests().isEmpty());
            assertThat(new String(receiver.requests().getFirst().body(), StandardCharsets.UTF_8)).isEqualTo(PUSH);
        }
    }

    @Test
    void aRepeatedEventIsNotSentTwice() throws Exception {
        Created gitHub = source("github", Sender.GITHUB);
        UUID first = sendLikeGitHub(gitHub, "push", "delivery-1", PUSH).id();
        Answer again = sendLikeGitHub(gitHub, "push", "delivery-1", PUSH);
        assertThat(again.id()).isEqualTo(first);
        assertThat(again.duplicate()).isTrue();
        assertThat(sendLikeGitHub(gitHub, "push", "delivery-2", PUSH).id()).isNotEqualTo(first);
        assertThat(sendLikeGitHub(source("fork", Sender.GITHUB), "push", "delivery-1", PUSH).id()).isNotEqualTo(first);
        assertThat(messages()).isEqualTo(3);

        Created stripe = source("stripe", Sender.STRIPE);
        expect(200, api.put(SOURCES + "/" + stripe.id() + "/secret", "{\"secret\":\"" + STRIPE_SECRET + "\"}"));
        List<Callable<Answer>> calls = Stream.<Callable<Answer>>generate(() -> () -> sendLikeStripe(stripe,
                // Stripe tells how many endpoints still wait for the event, so its body changes
                "{\"id\":\"evt_1\",\"type\":\"invoice.paid\",\"pending_webhooks\":" + System.nanoTime() + "}")).limit(12).toList();
        List<Future<Answer>> answers;
        try (ExecutorService threads = Executors.newFixedThreadPool(12)) {
            answers = threads.invokeAll(calls);
        }
        assertThat(answers).extracting(answer -> answer.get().status()).containsOnly(200);
        assertThat(answers).extracting(answer -> answer.get().id()).containsOnly(answers.getFirst().get().id());
        assertThat(answers).extracting(answer -> answer.get().duplicate()).containsOnlyOnce(false);
        assertThat(messages()).isEqualTo(4);
    }

    @Test
    void anUnusualIdIsRememberedToo() {
        Created source = source("backup", Sender.OTHER);
        String address = source.address().replace("{secret}", source.secret());
        String id = "night 17 / ".repeat(100);

        UUID first = send(address, "{\"type\":\"backup.done\"}", "Idempotency-Key", id).id();

        assertThat(send(address, "{\"type\":\"backup.done\"}", "Idempotency-Key", id).id()).isEqualTo(first);
        // without an id every request is an event of its own
        assertThat(send(address, "{\"type\":\"backup.done\"}").id()).isNotEqualTo(send(address, "{\"type\":\"backup.done\"}").id());
        assertThat(api.get("/v1/messages/" + first).json().get("eventType").asString()).isEqualTo("backup.backup.done");
    }

    @Test
    void standardWebhooksOfSomebodyElse() {
        Created source = source("clerk", Sender.STANDARD_WEBHOOKS);
        SigningSecret secret = SigningSecret.generate();
        expect(200, api.put(SOURCES + "/" + source.id() + "/secret", "{\"secret\":\"" + secret.serialize() + "\"}"));
        String body = "{\"type\":\"user.created\",\"data\":{\"id\":\"user_1\"}}";
        Instant now = Instant.now();

        Answer answer = send(source.address(), body, "svix-id", "msg_1", "svix-timestamp", "" + now.getEpochSecond(),
                "svix-signature", WebhookSignature.sign(secret, "msg_1", now, body.getBytes(StandardCharsets.UTF_8)));

        assertThat(answer.status()).as(answer.text()).isEqualTo(200);
        assertThat(api.get("/v1/messages/" + answer.id()).json().get("eventType").asString()).isEqualTo("clerk.user.created");
    }

    @Test
    void whatIsRefusedIsNotStoredAndTheSourceSaysWhy() {
        assertThat(send("/in/" + UUID.randomUUID(), "{}").status()).isEqualTo(404);
        assertThat(send("/in/nothing", "{}").status()).isEqualTo(404);
        Created stripe = source("stripe", Sender.STRIPE);
        Answer tooEarly = sendLikeStripe(stripe, "{\"id\":\"evt_1\"}");
        assertThat(tooEarly.status()).isEqualTo(401);
        assertThat(lastRefusal(stripe)).isEqualTo(tooEarly.detail()).isEqualTo("the secret of the sender is not set yet");

        Created source = source("github", Sender.GITHUB);
        String signature = "sha256=" + hmac("something else", PUSH);
        assertThat(send(source.address(), PUSH, "X-Hub-Signature-256", signature).status()).isEqualTo(401);
        assertThat(lastRefusal(source)).startsWith("the signature is wrong");
        // the key of the API opens another door
        assertThat(send(source.address(), PUSH, "Authorization", "Bearer sf_nothing").status()).isEqualTo(401);
        assertThat(lastRefusal(source)).contains("X-Hub-Signature-256");

        String form = "payload=%7B%7D";
        assertThat(send(source.address(), form, "Content-Type", "application/x-www-form-urlencoded",
                "X-Hub-Signature-256", "sha256=" + hmac(source.secret(), form)).status()).isEqualTo(415);
        assertThat(lastRefusal(source)).contains("choose application/json");

        for (String body : List.of("", " ", "{", "{} {}", "Hello", "[".repeat(2000) + "]".repeat(2000), "[".repeat(500) + "]".repeat(500))) {
            assertThat(sendLikeGitHub(source, "push", "1", body).status()).as(body).isEqualTo(400);
            assertThat(lastRefusal(source)).isEqualTo("the body is not valid JSON");
        }

        assertThat(sendLikeGitHub(source, "push", "1", "\"" + "x".repeat(21_000) + "\"").status()).isEqualTo(413);
        assertThat(lastRefusal(source)).isEqualTo("the request body is larger than 20480 bytes");
        assertThat(messages()).isZero();
        assertThat(state(source).get("lastReceivedAt").isNull()).isTrue();
    }

    @Test
    void theLimitsOfTheTenantCountHereAsWell() {
        Created source = source("github", Sender.GITHUB);
        Api admin = new Api(port, Api.ADMIN_TOKEN);
        String limits = "/admin/tenants/" + tenant + "/limits";

        expect(200, admin.put(limits, "{\"payloadBytes\":10}"));
        assertThat(sendLikeGitHub(source, "push", "1", PUSH).status()).isEqualTo(413);
        assertThat(lastRefusal(source)).isEqualTo("the payload is larger than 10 bytes");

        expect(200, admin.put(limits, "{\"messagesPerMonth\":1}"));
        assertThat(sendLikeGitHub(source, "push", "1", PUSH).status()).isEqualTo(200);
        assertThat(sendLikeGitHub(source, "push", "2", PUSH).status()).isEqualTo(402);
        assertThat(lastRefusal(source)).contains("messages of this month are used up");
    }

    @Test
    void aStrangerCannotUseUpTheMessagesOfASecond() {
        expect(200, new Api(port, Api.ADMIN_TOKEN).put("/admin/tenants/" + tenant + "/limits", "{\"messagesPerSecond\":1}"));
        Created source = source("github", Sender.GITHUB);
        assertThat(Stream.generate(() -> send(source.address(), PUSH).status()).limit(30)).containsOnly(401);

        List<Integer> answers = Stream.generate(UUID::randomUUID).limit(20)
                .map(id -> sendLikeGitHub(source, "push", id.toString(), PUSH).status()).toList();

        assertThat(answers.subList(0, 10)).containsOnly(200);
        assertThat(answers).endsWith(429);
        assertThat(state(source).at("/lastRefusal/reason").asString()).contains("message per second");
    }

    @Test
    void theSourceShowsWhetherItWorksNow() {
        Created source = source("github", Sender.GITHUB);
        send(source.address(), PUSH);
        Instant refused = Instant.parse(state(source).at("/lastRefusal/at").asString());
        send(source.address(), PUSH, "X-Hub-Signature-256", "sha256=0");
        assertThat(state(source).at("/lastRefusal/at").asString()).as("not every request is worth a write").isEqualTo(refused.toString());

        sendLikeGitHub(source, "push", "1", PUSH);
        Instant received = Instant.parse(state(source).get("lastReceivedAt").asString());
        assertThat(received).isAfter(refused);
        sendLikeGitHub(source, "push", "2", PUSH);
        assertThat(state(source).get("lastReceivedAt").asString()).isEqualTo(received.toString());

        // a change is always visible at once
        send(source.address(), PUSH);
        assertThat(Instant.parse(state(source).at("/lastRefusal/at").asString())).isAfter(received);
        sendLikeGitHub(source, "push", "3", PUSH);
        assertThat(Instant.parse(state(source).get("lastReceivedAt").asString())).isAfter(received);
    }

    @Test
    void sourcesInTheApi() {
        Created gitHub = source("github", Sender.GITHUB);
        Created other = source("backup", Sender.OTHER);
        Created stripe = source("stripe", Sender.STRIPE);
        assertThat(gitHub.secret()).hasSize(43);
        assertThat(other.address()).endsWith("/{secret}");
        assertThat(stripe.secret()).isNull();
        assertThat(state(stripe).get("hasSecret").asBoolean()).isFalse();
        expect(200, api.put(SOURCES + "/" + stripe.id() + "/secret", "{\"secret\":\"" + STRIPE_SECRET + "\"}"));
        assertThat(state(stripe).get("hasSecret").asBoolean()).isTrue();

        Api.Response list = api.get(SOURCES);
        assertThat(list.json().get("data").valueStream().map(source -> source.get("name").asString())).containsExactly("backup", "github", "stripe");
        assertThat(list.text()).doesNotContain(gitHub.secret(), other.secret(), STRIPE_SECRET);
        assertThat(jdbc.sql("select string_agg(source::text, ' ') || string_agg(encode(secret, 'escape'), ' ') from source where tenant_id = :id")
                .param("id", tenant).query(String.class).single()).doesNotContain(gitHub.secret(), other.secret(), STRIPE_SECRET);

        assertThat(expect(409, api.post(SOURCES, "{\"name\":\"github\",\"sender\":\"GITHUB\"}")).text()).contains("already has a source");
        for (String wrong : List.of("{\"sender\":\"GITHUB\"}", "{\"name\":\"a\"}", "{\"name\":\"a.b\",\"sender\":\"GITHUB\"}",
                "{\"name\":\"\",\"sender\":\"GITHUB\"}", "{\"name\":\"a\",\"sender\":\"NOBODY\"}", "{\"name\":\"" + "a".repeat(51) + "\",\"sender\":\"GITHUB\"}")) {
            assertThat(api.post(SOURCES, wrong).status()).as(wrong).isEqualTo(400);
        }
        assertThat(api.put(SOURCES + "/" + stripe.id() + "/secret", "{}").text()).contains("Stripe shows it to you");
        assertThat(api.put(SOURCES + "/" + stripe.id() + "/secret", "{\"secret\":\"sk_test_123456\"}").text()).contains("starts with whsec_");
        assertThat(api.put(SOURCES + "/" + gitHub.id() + "/secret", "{\"secret\":\"my own secret\"}").status()).isEqualTo(400);

        String renewed = expect(200, api.put(SOURCES + "/" + gitHub.id() + "/secret", "{}")).json().get("secret").asString();
        assertThat(renewed).isNotEqualTo(gitHub.secret());
        assertThat(sendLikeGitHub(gitHub, "push", "1", PUSH).status()).isEqualTo(401);
        UUID message = sendLikeGitHub(new Created(gitHub.id(), gitHub.address(), renewed), "push", "1", PUSH).id();

        expect(204, api.delete(SOURCES + "/" + gitHub.id()));
        assertThat(send(gitHub.address(), PUSH).status()).isEqualTo(404);
        expect(200, api.get("/v1/messages/" + message));
        assertThat(api.get(SOURCES).json().get("data").size()).isEqualTo(2);
        expect(204, api.delete("/v1/consumers/shop"));
        assertThat(send(other.address().replace("{secret}", other.secret()), "{}").status()).isEqualTo(404);
    }

    @Test
    void nobodySeesTheSourcesOfOthers() {
        String path = SOURCES + "/" + source("github", Sender.GITHUB).id();
        Api stranger = Api.newTenant(port);
        stranger.createConsumer("shop");
        api.createConsumer("another");

        assertThat(stranger.get(SOURCES).json().get("data").size()).isZero();
        for (Api.Response answer : List.of(stranger.get(path), stranger.put(path + "/secret", "{}"), stranger.delete(path),
                api.get(path.replace("shop", "another")), api.delete(path.replace("shop", "another")))) {
            expect(404, answer);
        }
        expect(200, api.get(path));
    }

    @Test
    void aTenantCannotHaveAnyNumberOfSources() {
        jdbc.sql("""
                        insert into source (id, tenant_id, consumer_id, name, sender)
                        select gen_random_uuid(), tenant_id, id, 'source-' || number, 'STRIPE' from consumer, generate_series(1, 99) number
                        where tenant_id = :id""").param("id", tenant).update();

        source("the-last-one", Sender.GITHUB);

        assertThat(expect(409, api.post(SOURCES, "{\"name\":\"one-more\",\"sender\":\"GITHUB\"}")).text()).contains("limit of 100 sources");
    }

    /** GitHub alone has more than two hundred events, and the list is about those of the tenant itself. */
    @Test
    void eventsOfOthersAreNotMissingInTheListOfEvents() {
        sendLikeGitHub(source("github", Sender.GITHUB), "push", "1", PUSH);
        api.send("shop", "github", "{}");
        api.send("shop", "githubber.push", "{}");

        assertThat(catalogue.missing(tenant)).containsExactly("github", "githubber.push");
    }

    @ParameterizedTest
    @ValueSource(strings = {"GET", "PUT", "DELETE"})
    void theAddressIsOnlyForSending(String method) {
        Created source = source("github", Sender.GITHUB);

        assertThat(new Api(port, null).send(method, source.address(), method.equals("PUT") ? "{}" : null, java.util.Map.of()).status()).isEqualTo(405);
    }
}
