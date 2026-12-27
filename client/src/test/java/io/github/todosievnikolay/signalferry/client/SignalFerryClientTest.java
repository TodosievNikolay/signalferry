package io.github.todosievnikolay.signalferry.client;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatIllegalArgumentException;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** What the client does when things go wrong. ClientIT in the server module shows that both speak the same language. */
class SignalFerryClientTest {

    private static final String KEY = "sf_test";
    private static final UUID ID = UUID.fromString("0198c5a0-0000-7000-8000-000000000001");
    private static final String ACCEPTED = "{\"id\":\"" + ID + "\",\"deliveries\":2}";
    private static final Message MESSAGE = Message.of("order.created", "{\"total\":49.90}").withKey("order-1");
    private static final String CREATED = """
            {"endpoint":{"id":"%s","url":"https://example.com","description":"","eventTypes":[],"status":"%s",
             "statusReason":null,"health":{"consecutiveFailures":0,"failingSince":null,"circuitOpenUntil":null},
             "createdAt":"2026-12-23T10:00:00Z","updatedAt":"2026-12-23T10:00:00Z"},"secret":"top-secret"}""";

    private FakeServer server;
    private SignalFerryClient client;

    @BeforeEach
    void start() throws IOException {
        server = new FakeServer();
        client = SignalFerryClient.create(server.address(), KEY);
    }

    @AfterEach
    void stop() {
        server.close();
    }

    private static String addressWhereNobodyListens() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return "http://localhost:" + socket.getLocalPort();
        }
    }

    @Test
    void sendsAMessage() {
        server.answer(202, ACCEPTED, "Idempotent-Replayed", "true");

        assertThat(client.send("shop-1", MESSAGE)).isEqualTo(new Accepted(ID, 2, true));

        FakeServer.Received request = server.requests.get(0);
        assertThat(request.method() + " " + request.path()).isEqualTo("POST /v1/consumers/shop-1/messages");
        assertThat(request.authorization()).isEqualTo("Bearer sf_test");
        assertThat(request.idempotencyKey()).isEqualTo("order-1");
        assertThat(request.body()).isEqualTo("{\"eventType\":\"order.created\",\"payload\":{\"total\":49.90}}");
    }

    @Test
    void repeatsAMessageWithTheSameKeyUntilThereIsAnAnswer() {
        server.answer(500, "").answer(503, "<html>busy</html>").loseTheAnswer().answer(202, ACCEPTED);

        // no key of its own: the random one must stay the same too
        assertThat(client.send("shop-1", Message.of("order.created", "{}")).id()).isEqualTo(ID);

        assertThat(server.requests).hasSize(4);
        assertThat(server.requests.stream().map(FakeServer.Received::idempotencyKey).distinct()).hasSize(1).doesNotContainNull();
    }

    @Test
    void doesNotWaitForeverForTheRestOfAnAnswer() {
        client = SignalFerryClient.builder(KEY, server.address()).timeout(Duration.ofMillis(300)).build();
        server.stopInTheMiddle().answer(202, ACCEPTED);

        assertThat(client.send("shop-1", MESSAGE).id()).isEqualTo(ID);
        assertThat(server.requests).hasSize(2);
    }

    @Test
    void waitsAsLongAsTheServerAsksFor() {
        server.answer(429, "{\"detail\":\"slow down\"}", "Retry-After", "1").answer(202, ACCEPTED);

        client.send("shop-1", MESSAGE);

        long pause = server.requests.get(1).atNanos() - server.requests.get(0).atNanos();
        assertThat(Duration.ofNanos(pause)).isBetween(Duration.ofSeconds(1), Duration.ofSeconds(3));
    }

    @Test
    void doesNotWaitIfItWouldGiveUpAnyway() {
        server.answer(429, "{\"detail\":\"slow down\"}", "Retry-After", "3600");

        assertThatThrownBy(() -> client.send("shop-1", MESSAGE)).isInstanceOf(UnavailableException.class)
                .hasMessageStartingWith("POST /v1/consumers/shop-1/messages: 429 slow down; gave up after 1 attempt in ");
    }

    @Test
    void givesUpAfterAWhile() {
        client = SignalFerryClient.builder(KEY, server.address()).retryFor(Duration.ofMillis(700)).build();
        IntStream.range(0, 20).forEach(i -> server.loseTheAnswer());

        assertThatThrownBy(() -> client.send("shop-1", MESSAGE)).isInstanceOf(UnavailableException.class)
                .hasMessageContaining("the connection broke").hasCauseInstanceOf(IOException.class);
        assertThat(server.requests).hasSizeBetween(3, 6);
    }

    @Test
    void canBeToldNotToRepeat() {
        client = SignalFerryClient.builder(KEY, server.address()).retryFor(Duration.ZERO).build();
        server.answer(500, "");

        assertThatThrownBy(() -> client.send("shop-1", MESSAGE)).isInstanceOf(UnavailableException.class);
        assertThat(server.requests).hasSize(1);
    }

    @Test
    void doesNotRepeatWhatTheServerRefuses() {
        server.answer(400, "{\"detail\":\"validation failed\",\"errors\":{\"url\":\"must not be blank\"}}")
                .answer(301, "", "Location", "https://example.com");

        RefusedException refused = catchThrowableOfType(RefusedException.class,
                () -> client.createEndpoint("shop-1", "", "", List.of()));
        assertThat(refused.status()).isEqualTo(400);
        assertThat(refused.errors()).containsEntry("url", "must not be blank");
        assertThat(refused).hasMessage(
                "POST /v1/consumers/shop-1/endpoints: 400 validation failed {url=must not be blank}");
        assertThatThrownBy(() -> client.consumer("shop-1")).isInstanceOf(RefusedException.class).hasMessageEndingWith(": 301");
        assertThat(server.requests).hasSize(2);
    }

    @Test
    void doesNotCreateTwoEndpointsWhenAnAnswerIsLost() {
        server.loseTheAnswer();

        assertThatThrownBy(() -> client.createEndpoint("shop-1", "https://example.com", "", List.of()))
                .isInstanceOf(UnavailableException.class).hasMessageContaining("may have been carried out");
        assertThat(server.requests).hasSize(1);
    }

    @Test
    void repeatsAnythingThatHasSurelyNotBeenDone() throws IOException {
        client = SignalFerryClient.builder(KEY, addressWhereNobodyListens(), server.address()).build();
        server.answer(429, "").answer(201, CREATED.formatted(ID, "ACTIVE"));

        assertThat(client.createEndpoint("shop-1", "https://example.com", "", List.of()).secret()).isEqualTo("top-secret");
        assertThat(server.requests).hasSize(2);
    }

    @Test
    void aLinkIntoThePortalCanBeCreatedTwice() {
        server.loseTheAnswer().answer(201, "{\"url\":\"https://example.com/portal/open/top-secret\",\"expiresAt\":\"2026-12-23T10:00:00Z\"}");

        PortalLink link = client.createPortalLink("shop-1", "https://acme.example/settings");

        assertThat(link).isEqualTo(new PortalLink("https://example.com/portal/open/top-secret", Instant.parse("2026-12-23T10:00:00Z")));
        assertThat(link.toString()).doesNotContain("top-secret");
        assertThat(server.requests).hasSize(2).allSatisfy(request -> {
            assertThat(request.path()).isEqualTo("/v1/consumers/shop-1/portal-links");
            assertThat(request.body()).isEqualTo("{\"validMinutes\":10,\"returnUrl\":\"https://acme.example/settings\"}");
        });
    }

    @Test
    void anEventCanBeDescribedTwice() {
        server.loseTheAnswer().answer(200, "{\"name\":\"order.paid\",\"description\":\"\",\"example\":{\"total\": 1.50}}");

        assertThat(client.putEventType("order.paid", "", "{\"total\":1.50}").example()).isEqualTo("{\"total\":1.50}");

        assertThat(server.requests).hasSize(2).allSatisfy(request -> {
            assertThat(request.method() + " " + request.path()).isEqualTo("PUT /v1/event-types/order.paid");
            assertThat(request.body()).isEqualTo("{\"description\":\"\",\"example\":{\"total\":1.50}}");
        });
        assertThatIllegalArgumentException().isThrownBy(() -> client.putEventType("order.paid", "", "{oops}"))
                .withMessageStartingWith("the example is not JSON: ");
        for (String name : List.of("", ".", "..", "order.*", "../consumers", "a/b", "order.")) {
            assertThatIllegalArgumentException().as(name).isThrownBy(() -> client.putEventType(name, "", null));
            assertThatIllegalArgumentException().as(name).isThrownBy(() -> client.deleteEventType(name));
        }
        assertThat(server.requests).hasSize(2);
    }

    @Test
    void aRepeatedDeleteMayFindNothing() {
        server.loseTheAnswer().answer(404, "{\"detail\":\"endpoint not found\"}")
                .answer(404, "{\"detail\":\"endpoint not found\"}");

        client.deleteEndpoint("shop-1", ID);
        assertThatThrownBy(() -> client.deleteEndpoint("shop-1", ID)).isInstanceOf(RefusedException.class)
                .hasMessageEndingWith(": 404 endpoint not found");
    }

    @Test
    void goesToTheNextNodeAndStaysThere() throws IOException {
        try (FakeServer second = new FakeServer()) {
            client = SignalFerryClient.builder(KEY, server.address(), second.address() + "/").build();
            server.loseTheAnswer();
            second.answer(202, ACCEPTED).answer(202, ACCEPTED);

            client.send("shop-1", MESSAGE);
            client.send("shop-1", MESSAGE);

            assertThat(server.requests).hasSize(1);
            assertThat(second.requests).hasSize(2);
            Duration pause = Duration.ofNanos(second.requests.get(0).atNanos() - server.requests.get(0).atNanos());
            assertThat(pause).as("the next node is asked at once").isLessThan(Duration.ofMillis(1000));
        }
    }

    @Test
    void anInterruptedThreadStopsWaiting() throws Exception {
        server.stopInTheMiddle();
        AtomicReference<Throwable> thrown = new AtomicReference<>();
        AtomicReference<Boolean> flag = new AtomicReference<>();
        Thread thread = new Thread(() -> {
            try {
                client.send("shop-1", MESSAGE);
            } catch (Throwable e) {
                thrown.set(e);
                flag.set(Thread.currentThread().isInterrupted());
            }
        });
        thread.start();
        while (server.requests.isEmpty()) {
            Thread.sleep(5);
        }

        thread.interrupt();
        thread.join(3000);

        assertThat(thrown.get()).isInstanceOf(UnavailableException.class).hasMessageEndingWith("interrupted");
        assertThat(flag.get()).as("the interrupt is not swallowed").isTrue();
    }

    @Test
    void loadsTheNextPageOnlyWhenItIsNeeded() {
        String consumer = "{\"key\":\"shop-%d\",\"name\":\"Shop\",\"createdAt\":\"2026-12-23T10:00:00Z\"}";
        String first = IntStream.range(0, 2).mapToObj(consumer::formatted).collect(Collectors.joining(","));
        String page = "{\"data\":[" + first + "],\"nextCursor\":\"" + ID + "\"}";
        server.answer(200, page).answer(200, page).answer(200, "{\"data\":[" + consumer.formatted(2) + "],\"nextCursor\":null}");

        assertThat(client.consumers().limit(2)).extracting(Consumer::key).containsExactly("shop-0", "shop-1");
        assertThat(server.requests).hasSize(1);

        assertThat(client.consumers()).extracting(Consumer::key).containsExactly("shop-0", "shop-1", "shop-2");
        assertThat(server.requests.get(2).path()).isEqualTo("/v1/consumers?limit=100&cursor=" + ID);
    }

    @Test
    void saysWhenSomethingElseAnswers() {
        server.answer(200, "<html>Welcome</html>");

        assertThatThrownBy(() -> client.consumer("shop-1")).isInstanceOf(UnavailableException.class)
                .hasMessageEndingWith("does not answer like SignalFerry; is the address right?");
    }

    @Test
    void understandsAServerThatKnowsMore() {
        server.answer(201, CREATED.formatted(ID, "ARCHIVED"));

        assertThat(client.createEndpoint("shop-1", "https://example.com", "", List.of()).endpoint().status())
                .isEqualTo(Endpoint.Status.UNKNOWN);
    }

    @Test
    void anEndpointCanHaveHeadersOfItsOwn() {
        server.answer(201, CREATED.formatted(ID, "ACTIVE")).answer(200, "{\"id\":\"" + ID + "\",\"headerNames\":[\"X-Key\"],"
                + "\"health\":{\"consecutiveFailures\":0}}");

        Endpoint.Created created = client.createEndpoint("shop-1", Endpoint.at("https://example.com")
                .header("Authorization", "Bearer \"a\"").eventTypes(List.of("order.*")));
        Endpoint changed = client.updateEndpoint("shop-1", ID, Endpoint.change().header("X-Key", "b").withoutHeader("Authorization"));

        assertThat(created.endpoint().headerNames()).as("an older server does not know them").isEmpty();
        assertThat(changed.headerNames()).containsExactly("X-Key");
        assertThat(server.requests).extracting(FakeServer.Received::body).containsExactly(
                "{\"url\":\"https://example.com\",\"eventTypes\":[\"order.*\"],\"headers\":{\"Authorization\":\"Bearer \\\"a\\\"\"}}",
                "{\"headers\":{\"X-Key\":\"b\",\"Authorization\":null}}");
        assertThat(Endpoint.pause().json()).isEqualTo("{\"status\":\"PAUSED\"}");
        assertThat(Endpoint.change().header("X-Key", "very-secret").toString()).doesNotContain("very-secret");
    }

    @Test
    void anEndpointCanChooseEventsByTheirContent() {
        server.answer(201, CREATED.formatted(ID, "ACTIVE")).answer(200, "{\"id\":\"" + ID + "\",\"health\":{\"consecutiveFailures\":0},"
                + "\"conditions\":[{\"field\":\"data.total\",\"operator\":\"BETWEEN\",\"values\":[\"1\",\"2\"]}]}");

        Endpoint.Created created = client.createEndpoint("shop-1", Endpoint.at("https://example.com").conditions(List.of(
                Condition.of("data.country", Condition.Operator.EQUALS, "PL", "\"DE\""), Condition.of("data.vat", Condition.Operator.MISSING))));
        Endpoint changed = client.updateEndpoint("shop-1", ID, Endpoint.change().conditions(List.of()));

        assertThat(created.endpoint().conditions()).as("an older server does not know them").isEmpty();
        assertThat(changed.conditions()).as("a newer server knows more")
                .containsExactly(Condition.of("data.total", Condition.Operator.UNKNOWN, "1", "2"));
        assertThat(server.requests).extracting(FakeServer.Received::body).containsExactly(
                "{\"url\":\"https://example.com\",\"conditions\":[{\"field\":\"data.country\",\"operator\":\"EQUALS\",\"values\":[\"PL\",\"\\\"DE\\\"\"]},"
                        + "{\"field\":\"data.vat\",\"operator\":\"MISSING\",\"values\":[]}]}",
                "{\"conditions\":[]}");
    }

    @Test
    void secretsAndPayloadsStayOutOfLogs() {
        server.answer(201, CREATED.formatted(ID, "ACTIVE"));

        assertThat(client.createEndpoint("shop-1", "https://example.com", "", List.of()).toString()).doesNotContain("top-secret");
        assertThatThrownBy(() -> client.createEndpoint("shop-1", "https://example.com", "", List.of(), "{text: 1}"))
                .isInstanceOf(IllegalArgumentException.class).hasMessageStartingWith("the template");
        assertThatThrownBy(() -> Endpoint.change().template("")).isInstanceOf(IllegalArgumentException.class);
        assertThat(MESSAGE.toString()).isEqualTo("Message[order.created, key order-1]");
        // java.net.http would print the header with the key
        assertThatIllegalArgumentException().isThrownBy(() -> SignalFerryClient.create(server.address(), "sf_a\nsf_b"))
                .withMessage("this is not an API key");
    }

    @Test
    void acceptsAnApiKeyWithALineBreakAtTheEnd() {
        server.answer(202, ACCEPTED);

        SignalFerryClient.create(server.address(), "sf_from_a_file\n").send("shop-1", MESSAGE);

        assertThat(server.requests.get(0).authorization()).isEqualTo("Bearer sf_from_a_file");
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "..", "a/b", "../../admin", "a?b", "a b", "%2e%2e", "заказ"})
    void aConsumerKeyCannotLeadToAnotherUrl(String key) {
        assertThatIllegalArgumentException().isThrownBy(() -> client.send(key, MESSAGE));
        assertThat(server.requests).isEmpty();
    }

    @ParameterizedTest
    @ValueSource(strings = {"", "заказ-1", "order 1", "order-1\n"})
    void refusesIdempotencyKeysThatWouldNotArriveUnchanged(String key) {
        assertThatIllegalArgumentException().isThrownBy(() -> MESSAGE.withKey(key));
    }

    @Test
    void sendsTheOrderingKeyOnlyIfThereIsOne() {
        server.answer(202, ACCEPTED).answer(202, ACCEPTED);

        client.send("shop", MESSAGE);
        client.send("shop", MESSAGE.withOrderingKey("order \"17\""));
        List<String> bodies = List.of(server.requests.get(0).body(), server.requests.get(1).body());

        assertThat(bodies.get(0)).doesNotContain("orderingKey");
        assertThat(bodies.get(1)).isEqualTo("""
                {"eventType":"order.created","payload":{"total":49.90},"orderingKey":"order \\"17\\""}""");
        // the methods can be called in any order
        assertThat(MESSAGE.withOrderingKey("17").withKey("other").orderingKey()).isEqualTo("17");
    }

    @Test
    void refusesOrderingKeysThatTheServerWouldRefuse() {
        assertThatIllegalArgumentException().isThrownBy(() -> MESSAGE.withOrderingKey(""));
        assertThatIllegalArgumentException().isThrownBy(() -> MESSAGE.withOrderingKey("x".repeat(201)));
    }

    @Test
    void refusesAPayloadThatIsNotJson() {
        assertThatIllegalArgumentException().isThrownBy(() -> Message.of("order.created", "{}, \"eventType\": \"x\""))
                .withMessage("the payload is not JSON: unexpected character at position 2");
    }

    @ParameterizedTest
    @ValueSource(strings = {"hooks.example.com", "ftp://example.com", "https://example.com?x=1", "https:///path"})
    void refusesAddressesThatCannotWork(String address) {
        assertThatIllegalArgumentException().isThrownBy(() -> SignalFerryClient.create(address, KEY));
    }
}
