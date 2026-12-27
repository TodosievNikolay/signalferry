package io.github.todosievnikolay.signalferry.notice;

import static io.github.todosievnikolay.signalferry.support.Api.expect;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.todosievnikolay.signalferry.consumer.ConsumerService;
import io.github.todosievnikolay.signalferry.message.EventCatalogue;
import io.github.todosievnikolay.signalferry.message.EventType;
import io.github.todosievnikolay.signalferry.message.NoticeType;
import io.github.todosievnikolay.signalferry.signature.SigningSecret;
import io.github.todosievnikolay.signalferry.signature.WebhookVerifier;
import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.Receiver;
import io.github.todosievnikolay.signalferry.support.ServerTest;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.Executors;
import java.util.stream.StreamSupport;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** What a team hears about the endpoints of its customers. The test plays the scheduler, the deliveries are real. */
@ServerTest
class NoticesIT {

    private static final String FAILING = "signalferry.endpoint.failing";
    private static final String DISABLED = "signalferry.endpoint.disabled";
    private static final String RECOVERED = "signalferry.endpoint.recovered";
    private static final JsonMapper JSON = JsonMapper.builder().build();

    @LocalServerPort
    private int port;
    @Autowired
    private EndpointNotices endpointNotices;
    @Autowired
    private UsageNotices usageNotices;
    @Autowired
    private EventCatalogue catalogue;
    @Autowired
    private ConsumerService consumers;
    @Autowired
    private JdbcClient jdbc;
    private UUID tenant;
    private Api api;
    /** The consumer that gets the notices. */
    private String team;

    @BeforeEach
    void createTenant() {
        JsonNode created = expect(201, new Api(port, Api.ADMIN_TOKEN).post("/admin/tenants", "{\"name\":\"Acme\"}")).json();
        tenant = UUID.fromString(created.get("id").asString());
        api = new Api(port, created.get("apiKey").asString());
        expect(200, api.put("/v1/consumers/shop-42", "{\"name\":\"Harbour Coffee\"}"));
    }

    private void turnOn() {
        team = expect(200, api.put("/v1/notices", "")).json().get("consumer").asString();
    }

    /** Nobody answers there. These tests look at what is stored. */
    private void turnOnWithEndpoint() {
        turnOn();
        api.createEndpoint(team, "http://127.0.0.1:1/");
    }

    private JsonNode messages() {
        return expect(200, api.get("/v1/consumers/" + team + "/messages?limit=100")).json().get("data");
    }

    /** The names of all notices, oldest first. */
    private List<String> notices() {
        return StreamSupport.stream(messages().spliterator(), false).map(message -> message.get("eventType").asString()).toList().reversed();
    }

    private JsonNode latest() {
        return JSON.readTree(messages().get(0).get("body").toString()).get("data");
    }

    private void failingSince(UUID endpoint, String since) {
        jdbc.sql("update endpoint set consecutive_failures = 9, failing_since = now() - :since::interval where id = :id")
                .param("since", since).param("id", endpoint).update();
    }

    private void activate(UUID endpoint) {
        expect(200, api.patch("/v1/consumers/shop-42/endpoints/" + endpoint, "{\"status\":\"ACTIVE\"}"));
    }

    @Test
    void nobodyCanChooseTheKeyOfTheTeam() {
        assertThat(expect(200, api.get("/v1/notices")).text()).isEqualTo("{\"consumer\":null}");
        // an application takes the names of its customers as keys, and one of them has a clever name
        api.createConsumer("signalferry-notices");
        assertThat(expect(200, api.get("/v1/notices")).text()).isEqualTo("{\"consumer\":null}");

        turnOn();
        String first = team;
        turnOn();
        assertThat(team).isEqualTo(first).matches("signalferry-notices-[0-9a-f]{10}");
        assertThat(expect(200, api.get("/v1/notices")).json().get("consumer").asString()).isEqualTo(team);
        turnOnWithEndpoint();
        failingSince(api.createEndpoint("shop-42", "https://example.com/down").id(), "2 days");
        endpointNotices.keepsFailing();
        assertThat(notices()).containsExactly(FAILING);
        assertThat(expect(200, api.get("/v1/consumers/signalferry-notices/messages")).json().get("data")).isEmpty();

        expect(204, api.delete("/v1/notices"));
        expect(204, api.delete("/v1/notices"));
        expect(404, api.get("/v1/consumers/" + team));
        turnOnWithEndpoint();
        assertThat(team).isNotEqualTo(first);
        endpointNotices.keepsFailing();
        assertThat(notices()).as("the new channel has not heard it yet").containsExactly(FAILING);
    }

    @Test
    void theTeamHearsThatAnEndpointWasSwitchedOffAndThatItWorksAgain() throws Exception {
        try (Receiver channel = new Receiver(); Receiver customer = new Receiver().behave(Receiver.status(410))) {
            turnOn();
            String secret = api.createEndpoint(team, channel.url()).secret();
            UUID endpoint = api.createEndpoint("shop-42", customer.url()).id();

            api.send("shop-42", "order.created", "{}");

            await().until(() -> channel.requests().size() == 1);
            Receiver.Request request = channel.requests().getFirst();
            new WebhookVerifier(SigningSecret.parse(secret)).verify(request.id(), request.timestamp(), request.signature(), request.body());
            JsonNode body = JSON.readTree(request.body());
            assertThat(body.get("type").asString()).isEqualTo(DISABLED);
            assertThat(body.get("data")).isEqualTo(JSON.createObjectNode()
                    .put("text", "The endpoint of Harbour Coffee (shop-42) at 127.0.0.1:" + customer.port() + " was switched off because the receiver "
                            + "answered 410 Gone. New events are not kept for it until somebody activates it again.")
                    .put("link", "http://localhost:8086/app/consumers/shop-42/endpoints/" + endpoint)
                    .put("consumer", "shop-42").put("endpointId", endpoint.toString()).put("url", customer.url())
                    .put("reason", "the receiver answered 410 Gone"));

            // that somebody has activated it does not prove that it works
            customer.behave(Receiver.status(200));
            activate(endpoint);
            endpointNotices.keepsFailing();
            assertThat(notices()).containsExactly(DISABLED);
            api.send("shop-42", "order.created", "{}");
            await().until(() -> channel.requests().size() == 2);
            api.send("shop-42", "order.created", "{}");
            await().until(() -> customer.requests().size() == 3);

            assertThat(notices()).containsExactly(DISABLED, RECOVERED);
            assertThat(latest().get("text").asString()).isEqualTo("The endpoint of Harbour Coffee (shop-42) at 127.0.0.1:" + customer.port() + " works again.");
        }
    }

    @Test
    void everyOutageIsReportedOnce() {
        try (Receiver customer = new Receiver()) {
            turnOnWithEndpoint();
            UUID endpoint = api.createEndpoint("shop-42", customer.url()).id();
            failingSince(endpoint, "23 hours");
            endpointNotices.keepsFailing();
            assertThat(notices()).isEmpty();

            failingSince(endpoint, "25 hours");
            endpointNotices.keepsFailing();
            endpointNotices.keepsFailing();
            assertThat(notices()).containsExactly(FAILING);
            assertThat(latest().get("text").asString()).contains(" keeps failing. If nothing changes, it is switched off after ").endsWith(" UTC.");
            assertThat(latest().get("disabledAfter").asString()).isGreaterThan(latest().get("failingSince").asString());

            api.send("shop-42", "order.created", "{}");
            await().until(() -> notices().size() == 2);
            failingSince(endpoint, "25 hours");
            endpointNotices.keepsFailing();
            assertThat(notices()).containsExactly(FAILING, RECOVERED, FAILING);

            // switched off, activated by somebody, and broken again: that is another outage
            customer.behave(Receiver.status(410));
            api.send("shop-42", "order.created", "{}");
            await().until(() -> notices().size() == 4);
            activate(endpoint);
            failingSince(endpoint, "25 hours");
            endpointNotices.keepsFailing();
            assertThat(notices()).containsExactly(FAILING, RECOVERED, FAILING, DISABLED, FAILING);
        }
    }

    @Test
    void whoeverTurnsThemOnHearsAboutTheOutagesOfToday() {
        try (Receiver gone = new Receiver().behave(Receiver.status(410))) {
            UUID old = api.createEndpoint("shop-42", gone.url()).id();
            api.send("shop-42", "order.created", "{}");
            await().until(() -> expect(200, api.get("/v1/consumers/shop-42/endpoints/" + old)).text().contains("DISABLED"));
            UUID failing = api.createEndpoint("shop-42", "https://example.com/down").id();
            failingSince(failing, "2 days");
            endpointNotices.keepsFailing();
            assertThat(jdbc.sql("select count(*) from endpoint where tenant_id = :id and noticed is not null").param("id", tenant)
                    .query(Integer.class).single()).isZero();

            turnOn();
            endpointNotices.keepsFailing();
            assertThat(notices()).as("nobody would get it yet").isEmpty();

            turnOnWithEndpoint();
            endpointNotices.keepsFailing();

            assertThat(notices()).containsExactly(FAILING);
            assertThat(latest().get("endpointId").asString()).isEqualTo(failing.toString());
        }
    }

    @Test
    void oneNodeIsEnoughForMoreThanABatchAndTwoSayNothingTwice() throws Exception {
        turnOnWithEndpoint();
        for (int i = 0; i < 130; i++) {
            failingSince(api.createEndpoint("shop-42", "https://example.com/" + i).id(), "2 days");
        }
        Callable<Void> node = () -> {
            endpointNotices.keepsFailing();
            return null;
        };
        try (var nodes = Executors.newFixedThreadPool(2)) {
            for (var result : nodes.invokeAll(Collections.nCopies(2, node))) {
                result.get();
            }
        }
        endpointNotices.keepsFailing();

        List<String> endpoints = jdbc.sql("""
                        select body::json #>> '{data,endpointId}' from message where tenant_id = :id and event_type = :type""")
                .param("id", tenant).param("type", FAILING).query(String.class).list();
        assertThat(endpoints).hasSize(130).doesNotHaveDuplicates();
    }

    @Test
    void aBrokenEndpointForNoticesIsNoEndlessLoop() {
        try (Receiver good = new Receiver(); Receiver bad = new Receiver().behave(Receiver.status(410))) {
            turnOn();
            api.createEndpoint(team, good.url());
            UUID broken = api.createEndpoint(team, bad.url()).id();
            failingSince(api.createEndpoint("shop-42", "https://example.com/down").id(), "2 days");

            endpointNotices.keepsFailing();

            // the second one says that the endpoint for notices itself was switched off
            await().until(() -> good.requests().size() == 2);
            assertThat(notices()).containsExactly(FAILING, DISABLED);
            assertThat(latest().get("endpointId").asString()).isEqualTo(broken.toString());
            assertThat(bad.requests()).hasSize(1);
        }
    }

    @Test
    void onlyTheTeamOfTheSameTenantHearsIt() {
        turnOnWithEndpoint();
        Api stranger = Api.newTenant(port);
        stranger.createConsumer("shop-42");
        String strangers = expect(200, stranger.put("/v1/notices", "")).json().get("consumer").asString();
        stranger.createEndpoint(strangers, "http://127.0.0.1:1/");
        failingSince(api.createEndpoint("shop-42", "https://example.com/down").id(), "2 days");

        endpointNotices.keepsFailing();

        assertThat(notices()).containsExactly(FAILING);
        assertThat(expect(200, stranger.get("/v1/consumers/" + strangers + "/messages")).json().get("data")).isEmpty();
        assertThat(expect(200, api.get("/v1/consumers/shop-42/messages")).json().get("data")).as("the customer gets nothing").isEmpty();
    }

    @Test
    void aChatSeesNeitherTheSecretPartOfAnAddressNorAStrangeName() {
        turnOnWithEndpoint();
        expect(200, api.put("/v1/consumers/shop-42", "{\"name\":\"Harbour\\n\\nCoffee\"}"));
        String url = "https://hooks.example.com/T0/" + "secret".repeat(300);
        failingSince(api.createEndpoint("shop-42", url).id(), "2 days");

        endpointNotices.keepsFailing();

        assertThat(latest().get("text").asString()).startsWith("The endpoint of Harbour Coffee (shop-42) at hooks.example.com keeps failing.").doesNotContain("secret");
        assertThat(latest().get("url").asString()).isEqualTo(url);
    }

    @Test
    void theUsageOfTheMonthIsToldTwiceAndNoticesAreNotCounted() {
        turnOn();
        String limits = "/admin/tenants/" + tenant + "/limits";
        expect(200, new Api(port, Api.ADMIN_TOKEN).put(limits, "{\"messagesPerMonth\":5}"));
        for (int i = 0; i < 3; i++) {
            api.send("shop-42", "order.created", "{}");
        }
        usageNotices.send();
        assertThat(notices()).isEmpty();

        api.send("shop-42", "order.created", "{}");
        usageNotices.send();
        assertThat(notices()).as("nobody would get it yet").isEmpty();
        turnOnWithEndpoint();
        usageNotices.send();
        usageNotices.send();
        assertThat(notices()).containsExactly("signalferry.usage.high");
        assertThat(latest().get("text").asString()).startsWith("80% of the 5 messages of ").contains("When all of them are, new ones are refused until 1 ");
        assertThat(latest().get("refused").asBoolean()).isFalse();

        api.send("shop-42", "order.created", "{}");
        expect(402, api.post("/v1/consumers/shop-42/messages", "{\"eventType\":\"order.created\",\"payload\":{}}"));
        usageNotices.send();
        usageNotices.send();
        assertThat(notices()).containsExactly("signalferry.usage.high", "signalferry.usage.used_up");
        assertThat(latest().get("text").asString()).startsWith("All 5 messages of ").contains(" are used up. New ones are refused until 1 ");
        assertThat(latest().get("refused").asBoolean()).isTrue();
        assertThat(latest().get("link").asString()).isEqualTo("http://localhost:8086/app/usage");
        assertThat(expect(200, api.get("/v1/usage")).json().get("messages").asInt()).isEqualTo(5);
    }

    @Test
    void everyNoticeCanBeTriedOutAndLooksLikeItsExample() {
        try (Receiver channel = new Receiver()) {
            turnOn();
            String tests = "/v1/consumers/" + team + "/endpoints/" + api.createEndpoint(team, channel.url()).id() + "/test";
            for (EventType type : NoticeType.list()) {
                expect(202, api.post(tests, "{\"eventType\":\"" + type.name() + "\"}"));
                JsonNode example = JSON.readTree(type.example());
                assertThat(example.get("text").asString()).isNotBlank();
                assertThat(example.get("link").asString()).startsWith("https://signalferry.example.com/app/");
            }
            await().until(() -> channel.requests().size() == NoticeType.list().size());
            assertThat(channel.requests()).allSatisfy(request -> assertThat(JSON.readTree(request.body()).get("test").asBoolean()).isTrue());

            // the fields of the real ones, in the same order
            failingSince(api.createEndpoint("shop-42", "https://example.com/down").id(), "2 days");
            endpointNotices.keepsFailing();
            assertThat(latest().propertyNames()).containsExactlyElementsOf(
                    JSON.readTree(catalogue.listFor(tenant, consumers.get(tenant, team)).getFirst().example()).propertyNames());
        }
        String customer = "/v1/consumers/shop-42/endpoints/" + api.createEndpoint("shop-42", "https://example.com/hook").id() + "/test";
        expect(400, api.post(customer, "{\"eventType\":\"" + FAILING + "\"}"));
        assertThat(catalogue.missing(tenant)).as("nobody has to describe them for customers").isEmpty();
    }
}
