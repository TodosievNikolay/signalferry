package io.github.todosievnikolay.signalferry.client;

import static java.nio.charset.StandardCharsets.UTF_8;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import io.github.todosievnikolay.signalferry.signature.SigningSecret;
import io.github.todosievnikolay.signalferry.signature.WebhookVerifier;
import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.Browser;
import io.github.todosievnikolay.signalferry.support.Receiver;
import io.github.todosievnikolay.signalferry.support.ServerTest;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;

/** The Java client against the real server, so the two cannot drift apart. */
@ServerTest
class ClientIT {

    @LocalServerPort
    private int port;
    private final Receiver receiver = new Receiver();
    private String tenantId;
    private SignalFerryClient ferry;

    @BeforeEach
    void createTenant() {
        JsonNode tenant = Api.expect(201, new Api(port, Api.ADMIN_TOKEN).post("/admin/tenants", "{\"name\":\"Acme\"}")).json();
        tenantId = tenant.get("id").asString();
        ferry = SignalFerryClient.create("http://localhost:" + port, tenant.get("apiKey").asString());
        ferry.putConsumer("shop-1", "Shop 1");
    }

    @AfterEach
    void close() {
        receiver.close();
    }

    private Delivery.Details awaitDelivery(UUID id) throws InterruptedException {
        long deadline = System.nanoTime() + Duration.ofSeconds(8).toNanos();
        while (true) {
            Delivery.Details details = ferry.delivery(id);
            if (details.delivery().status() != Delivery.Status.PENDING) {
                return details;
            }
            assertThat(System.nanoTime()).as("%s is finished in time", details).isLessThan(deadline);
            Thread.sleep(20);
        }
    }

    private Delivery only(Delivery.Filter filter) {
        List<Delivery> deliveries = ferry.deliveries(filter).toList();
        assertThat(deliveries).hasSize(1);
        return deliveries.get(0);
    }

    @Test
    void aMessageArrivesUnchangedAndOnlyOnce() throws Exception {
        Endpoint.Created endpoint = ferry.createEndpoint("shop-1", receiver.url(), "", List.of("order.*"));
        Message message = Message.of("order.created", "{ \"total\": 0.1234567890123456789, \"text\": \"é 😀 \\\"\" }")
                .withKey("order-17-created");

        Accepted first = ferry.send("shop-1", message);
        Accepted second = ferry.send("shop-1", message);

        assertThat(first).isEqualTo(new Accepted(first.id(), 1, false));
        assertThat(second).isEqualTo(new Accepted(first.id(), 1, true));
        Delivery.Details details = awaitDelivery(only(Delivery.Filter.all().message(first.id())).id());
        assertThat(details.delivery().status()).isEqualTo(Delivery.Status.SUCCEEDED);
        assertThat(details.delivery().endpointId()).isEqualTo(endpoint.endpoint().id());
        assertThat(details.delivery().completedAt()).isAfterOrEqualTo(details.delivery().createdAt());
        assertThat(details.attempts()).singleElement().satisfies(attempt -> {
            assertThat(attempt.outcome()).isEqualTo("DELIVERED");
            assertThat(attempt.statusCode()).isEqualTo(details.delivery().lastStatusCode());
        });
        assertThat(receiver.requests()).singleElement().satisfies(request -> {
            assertThat(new String(request.body(), UTF_8))
                    .endsWith("\"data\":{\"total\":0.1234567890123456789,\"text\":\"é 😀 \\\"\"}}");
            new WebhookVerifier(SigningSecret.parse(endpoint.secret()))
                    .verify(request.id(), request.timestamp(), request.signature(), request.body());
        });
        assertThat(ferry.send("shop-1", Message.of("invoice.paid", "null")).deliveries()).isZero();
    }

    @Test
    void managesConsumers() {
        String name = "Shop \"1\" \\ é 😀\n";

        Consumer changed = ferry.putConsumer("shop-1", name);
        IntStream.range(0, 120).forEach(i -> ferry.putConsumer("more-" + i, "More"));

        assertThat(changed.name()).isEqualTo(name);
        assertThat(ferry.consumer("shop-1")).isEqualTo(changed);
        assertThat(ferry.consumers()).as("two pages, newest first").hasSize(121).endsWith(changed);
        ferry.deleteConsumer("shop-1");
        assertRefused(404, () -> ferry.consumer("shop-1"));
        assertRefused(404, () -> ferry.deleteConsumer("shop-1"));
    }

    @Test
    void managesEndpoints() throws Exception {
        Endpoint.Created created = ferry.createEndpoint("shop-1", receiver.url(), "first", List.of("order.*", "invoice.paid"));
        UUID id = created.endpoint().id();
        assertThat(created.endpoint().eventTypes()).containsExactly("order.*", "invoice.paid");
        assertThat(created.endpoint().health()).isEqualTo(new Endpoint.Health(0, null, null));
        assertThat(ferry.endpoint("shop-1", id)).isEqualTo(created.endpoint());
        assertThat(ferry.endpoints("shop-1")).containsExactly(created.endpoint());

        assertThat(ferry.updateEndpoint("shop-1", id, Endpoint.pause()).status()).isEqualTo(Endpoint.Status.PAUSED);
        Endpoint changed = ferry.updateEndpoint("shop-1", id, Endpoint.activate().description("second").eventTypes(List.of()));
        assertThat(changed.status()).isEqualTo(Endpoint.Status.ACTIVE);
        assertThat(changed.description()).isEqualTo("second");
        assertThat(changed.eventTypes()).isEmpty();
        assertThat(changed.url()).isEqualTo(receiver.url());
        assertThat(changed.template()).isNull();

        String template = "{\"text\":\"Order {{ data.id }}\",\"count\":1.50}";
        assertThat(ferry.updateEndpoint("shop-1", id, Endpoint.change().template(template)).template()).isEqualTo(template);
        assertThat(ferry.updateEndpoint("shop-1", id, Endpoint.change().description("third")).template()).isEqualTo(template);
        assertThat(ferry.updateEndpoint("shop-1", id, Endpoint.change().withoutTemplate()).template()).isNull();
        assertRefused(400, () -> ferry.updateEndpoint("shop-1", id, Endpoint.change().template("\"{{ order.id }}\"")));
        Endpoint second = ferry.createEndpoint("shop-1", receiver.url(), "", List.of("never"), template).endpoint();
        assertThat(second.template()).isEqualTo(template);
        ferry.deleteEndpoint("shop-1", second.id());

        List<Condition> conditions = List.of(Condition.of("data.country", Condition.Operator.EQUALS, "PL", "DE"),
                Condition.of("data.total", Condition.Operator.AT_LEAST, "100"));
        assertThat(changed.conditions()).isEmpty();
        assertThat(ferry.updateEndpoint("shop-1", id, Endpoint.change().conditions(conditions)).conditions()).isEqualTo(conditions);
        assertThat(ferry.updateEndpoint("shop-1", id, Endpoint.change().conditions(List.of())).conditions()).isEmpty();
        assertRefused(400, () -> ferry.updateEndpoint("shop-1", id,
                Endpoint.change().conditions(List.of(Condition.of("country", Condition.Operator.EXISTS)))));

        assertThat(ferry.updateEndpoint("shop-1", id, Endpoint.change().header("X-Key", "k").header("X-Shop", "1")).headerNames())
                .containsExactly("X-Key", "X-Shop");
        assertThat(ferry.updateEndpoint("shop-1", id, Endpoint.change().withoutHeader("X-Shop")).headerNames()).containsExactly("X-Key");
        assertRefused(400, () -> ferry.updateEndpoint("shop-1", id, Endpoint.change().header("Host", "example.com")));
        Endpoint third = ferry.createEndpoint("shop-1", Endpoint.at(receiver.url()).eventTypes(List.of("never")).header("X-Key", "k")).endpoint();
        assertThat(third.headerNames()).containsExactly("X-Key");
        assertThat(third.description()).isEmpty();
        ferry.deleteEndpoint("shop-1", third.id());

        String secret = ferry.rotateSecret("shop-1", id, 0);
        assertThat(awaitDelivery(ferry.sendTest("shop-1", id)).delivery().eventType()).isEqualTo("signalferry.test");
        Receiver.Request request = receiver.requests().getFirst();
        new WebhookVerifier(SigningSecret.parse(secret))
                .verify(request.id(), request.timestamp(), request.signature(), request.body());

        ferry.deleteEndpoint("shop-1", id);
        assertThat(ferry.endpoints("shop-1")).isEmpty();
    }

    @Test
    void describesEvents() throws Exception {
        String example = "{\"total\":49.90,\"text\":\"\\\"é\\\\\",\"list\":[true,null,{}]}";
        EventType paid = ferry.putEventType("order.paid", "Paid", " " + example + "\n");
        EventType created = ferry.putEventType("order.created", "", null);
        assertThat(paid).isEqualTo(new EventType("order.paid", "Paid", example));
        assertThat(created).isEqualTo(new EventType("order.created", "", null));
        assertThat(ferry.eventTypes()).containsExactly(created, paid);

        UUID endpoint = ferry.createEndpoint("shop-1", receiver.url(), "", List.of()).endpoint().id();
        assertThat(awaitDelivery(ferry.sendTest("shop-1", endpoint, "order.paid")).delivery().eventType()).isEqualTo("order.paid");
        assertThat(new String(receiver.requests().getFirst().body(), UTF_8)).endsWith(",\"test\":true,\"data\":" + example + "}");
        assertRefused(400, () -> ferry.sendTest("shop-1", endpoint, "order.created"));

        ferry.deleteEventType("order.created");
        assertThat(ferry.eventTypes()).containsExactly(paid);
        assertRefused(404, () -> ferry.deleteEventType("order.created"));
        assertRefused(400, () -> ferry.putEventType("order.created", "x".repeat(501), null));
    }

    @Test
    void letsACustomerIntoThePortal() {
        PortalLink link = ferry.createPortalLink("shop-1", null, Duration.ofDays(7));
        assertThat(link.expiresAt()).isBetween(Instant.now().plus(Duration.ofDays(6)), Instant.now().plus(Duration.ofDays(8)));
        String path = link.url().substring(link.url().indexOf("/portal/open/"));
        Browser browser = new Browser(port);
        assertThat(browser.get(path).location()).isEqualTo("/portal");
        assertThat(browser.get("/portal").text()).contains("Shop 1", "Acme");

        ferry.endPortalAccess("shop-1");

        assertThat(browser.get("/portal").status()).isEqualTo(302);
        assertRefused(404, () -> ferry.createPortalLink("unknown", null));
        assertRefused(400, () -> ferry.createPortalLink("shop-1", "javascript:alert(1)"));
        assertRefused(400, () -> ferry.createPortalLink("shop-1", null, Duration.ofDays(8)));
    }

    @Test
    void sendsDeliveriesAgain() throws Exception {
        UUID endpoint = ferry.createEndpoint("shop-1", receiver.url(), "", List.of()).endpoint().id();
        UUID message = ferry.send("shop-1", Message.of("order.created", "{}")).id();
        Delivery delivery = only(Delivery.Filter.all().message(message));
        awaitDelivery(delivery.id());

        assertThat(ferry.retryDelivery(delivery.id()).id()).isEqualTo(delivery.id());

        assertThat(awaitDelivery(delivery.id()).attempts()).hasSize(2);
        assertThat(ferry.deliveries(Delivery.Filter.all().endpoint(endpoint).status(Delivery.Status.SUCCEEDED))).hasSize(1);
        assertThat(ferry.deliveries(Delivery.Filter.all().endpoint(endpoint).status(Delivery.Status.FAILED))).isEmpty();
        assertThat(ferry.replayFailed("shop-1", endpoint, Instant.now().minusSeconds(60))).isZero();
    }

    @Test
    void explainsWhatIsWrong() {
        Message message = Message.of("order.created", "{}").withKey("order-1");
        ferry.send("shop-1", message);

        assertRefused(401, () -> SignalFerryClient.create("http://localhost:" + port, "sf_wrong").send("shop-1", message));
        assertRefused(404, () -> ferry.send("unknown", message));
        assertThat(assertRefused(409, () -> ferry.send("shop-1", Message.of("order.created", "{\"n\":1}").withKey("order-1"))))
                .hasMessageContaining("already used with a different message");
        assertThat(assertRefused(400, () -> ferry.send("shop-1", Message.of("not a type", "{}"))).errors()).containsKey("eventType");
        assertRefused(400, () -> ferry.createEndpoint("shop-1", "ftp://example.com", "", List.of()));
        assertRefused(413, () -> ferry.send("shop-1", Message.of("a.b", "\"" + "x".repeat(300_000) + "\"")));
        assertRefused(400, () -> ferry.send("shop-1", Message.of("a.b", "[".repeat(999) + "]".repeat(999))));
    }

    private static RefusedException assertRefused(int status, Runnable call) {
        RefusedException refused = catchThrowableOfType(RefusedException.class, call::run);
        assertThat(refused).isNotNull();
        assertThat(refused.status()).as(refused.getMessage()).isEqualTo(status);
        return refused;
    }

    @Test
    void waitsWhenTheLimitOfMessagesIsReached() {
        Api.expect(200, new Api(port, Api.ADMIN_TOKEN).put("/admin/tenants/" + tenantId + "/limits", "{\"messagesPerSecond\":2}"));
        long start = System.nanoTime();

        // 20 at once are allowed after a quiet moment
        List<UUID> ids = IntStream.range(0, 23).mapToObj(i -> ferry.send("shop-1", Message.of("a.b", "{}")).id()).toList();

        assertThat(ids).doesNotHaveDuplicates();
        assertThat(Duration.ofNanos(System.nanoTime() - start)).isGreaterThan(Duration.ofSeconds(1));
    }
}
