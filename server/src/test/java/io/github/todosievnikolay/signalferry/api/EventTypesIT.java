package io.github.todosievnikolay.signalferry.api;

import static io.github.todosievnikolay.signalferry.support.Api.expect;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.message.EventTypes;
import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.ServerTest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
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

@ServerTest
@TestPropertySource(properties = "signalferry.dispatcher.enabled=false")
class EventTypesIT {

    private static final String LIST = "/v1/event-types";

    @LocalServerPort
    private int port;
    private Api api;

    @BeforeEach
    void createTenant() {
        api = Api.newTenant(port);
    }

    private List<String> names() {
        return api.get(LIST).json().get("data").findValuesAsString("name");
    }

    @Test
    void anApplicationDescribesItsEventsAsOftenAsItLikes() {
        String example = "{\"total\":49.90,\"items\":[],\"note\":\"é\\u0000\"}";
        for (int i = 0; i < 2; i++) {
            expect(200, api.put(LIST + "/order.paid", "{\"description\":\"old\",\"example\":[1]}"));
            assertThat(expect(200, api.put(LIST + "/order.paid", "{\"description\":\"Paid\",\"example\":" + example + "}")).text())
                    .isEqualTo("{\"name\":\"order.paid\",\"description\":\"Paid\",\"example\":" + example + "}");
        }
        expect(200, api.put(LIST + "/order.Z", "{}"));
        expect(200, api.put(LIST + "/invoice_paid", "{\"example\":null}"));

        assertThat(api.get(LIST).text()).isEqualTo("{\"data\":[{\"name\":\"invoice_paid\",\"description\":\"\",\"example\":null},"
                + "{\"name\":\"order.Z\",\"description\":\"\",\"example\":null},"
                + "{\"name\":\"order.paid\",\"description\":\"Paid\",\"example\":" + example + "}],\"nextCursor\":null}");
    }

    @Test
    void theListDoesNotDecideWhatIsDelivered() {
        api.createConsumer("shop");
        api.createEndpoint("shop", "https://example.com/hook", "order.paid");
        expect(200, api.put(LIST + "/order.paid", "{}"));
        expect(204, api.delete(LIST + "/order.paid"));

        assertThat(names()).isEmpty();
        assertThat(api.delete(LIST + "/order.paid").status()).isEqualTo(404);
        assertThat(api.deliveryOf(api.send("shop", "order.paid", "{}")).get("status").asString()).isEqualTo("PENDING");
    }

    @Test
    void aTestCanCarryTheExample() {
        api.createConsumer("shop");
        String path = "/v1/consumers/shop/endpoints/" + api.createEndpoint("shop", "https://example.com/hook", "a.b").id() + "/test";
        api.createEndpoint("shop", "https://example.com/other");
        expect(200, api.put(LIST + "/order.paid", "{\"example\":{\"total\":49.90,\"test\":false}}"));
        expect(200, api.put(LIST + "/order.sent", "{}"));

        String message = message(expect(202, api.post(path, "{\"eventType\":\"order.paid\"}")));

        assertThat(message).containsPattern("\"body\":\\{\"type\":\"order.paid\",\"timestamp\":\"[^\"]+\",\"test\":true,"
                + "\"data\":\\{\"total\":49.90,\"test\":false}}");
        assertThat(api.get("/v1/deliveries").json().get("data")).as("only to this endpoint").hasSize(1);
        for (String nothing : new String[] {null, "{}", "{\"eventType\":null}"}) {
            assertThat(message(expect(202, api.post(path, nothing)))).contains("\"type\":\"signalferry.test\"", ",\"test\":true,");
        }
        UUID real = api.send("shop", "order.paid", "{\"total\":1}");
        assertThat(api.get("/v1/messages/" + real).json().get("body").has("test")).isFalse();
    }

    /** As text, because reading numbers would change them. */
    private String message(Api.Response sent) {
        return api.get("/v1/messages/" + sent.json().get("messageId").asString()).text();
    }

    @Test
    void aTestNeedsAnExampleFromTheOwnList() {
        api.createConsumer("shop");
        String path = "/v1/consumers/shop/endpoints/" + api.createEndpoint("shop", "https://example.com/hook").id() + "/test";
        expect(200, api.put(LIST + "/order.sent", "{}"));
        expect(200, Api.newTenant(port).put(LIST + "/order.paid", "{\"example\":{\"secret\":1}}"));

        for (String type : List.of("order.sent", "order.paid", "unknown")) {
            assertThat(expect(400, api.post(path, "{\"eventType\":\"" + type + "\"}")).text())
                    .contains("the list of events has no example of " + type).doesNotContain("secret");
        }
        assertThat(api.post(path, "{\"eventType\":\"order.*\"}").status()).isEqualTo(400);
        assertThat(api.get("/v1/deliveries").json().get("data")).isEmpty();
    }

    /** The rule exists twice: in SQL for messages, and in Java for the pages. */
    @Test
    void bothSidesAgreeOnWhatAnEndpointGets() {
        api.createConsumer("shop");
        Map<UUID, List<String>> endpoints = new HashMap<>();
        for (List<String> filters : List.of(List.<String>of(), List.of("order.*"), List.of("order"), List.of("order.item.*"),
                List.of("order.paid", "invoice.*"), List.of("ord.*"))) {
            endpoints.put(api.createEndpoint("shop", "https://example.com/hook", filters.toArray(String[]::new)).id(), filters);
        }
        for (String type : List.of("order", "order.paid", "order.item", "order.item.added", "order-item.added", "orders.paid", "Order.paid",
                "invoice.paid", "ord.x")) {
            UUID message = api.send("shop", type, "{}");

            Stream<UUID> expected = endpoints.keySet().stream().filter(id -> EventTypes.matches(endpoints.get(id), type));

            assertThat(api.get("/v1/deliveries?messageId=" + message).json().get("data").findValuesAsString("endpointId")).as(type)
                    .containsExactlyInAnyOrderElementsOf(expected.map(UUID::toString).toList());
        }
    }

    @Test
    void everyTenantHasItsOwnList() {
        Api stranger = Api.newTenant(port);
        expect(200, api.put(LIST + "/order.paid", "{\"description\":\"ours\"}"));
        expect(200, stranger.put(LIST + "/order.paid", "{\"description\":\"theirs\"}"));

        expect(204, stranger.delete(LIST + "/order.paid"));

        assertThat(api.get(LIST).text()).contains("ours").doesNotContain("theirs");
        assertThat(new Api(port, null).get(LIST).status()).isEqualTo(401);
        assertThat(new Api(port, null).put(LIST + "/order.paid", "{}").status()).isEqualTo(401);
    }

    @ParameterizedTest
    @ValueSource(strings = {"order.*", "order..paid", "a%20b", "order.", "%C3%A9"})
    void aNameIsTheSameAsInAMessage(String name) {
        assertThat(expect(400, api.put(LIST + "/" + name, "{}")).text()).contains("the name of an event consists of");
    }

    @Test
    void whatIsTooLongOrBrokenIsRefused() {
        String path = LIST + "/order.paid";

        assertThat(api.put(LIST + "/" + "x".repeat(201), "{}").status()).isEqualTo(400);
        assertThat(api.put(path, "{\"description\":\"" + "x".repeat(501) + "\"}").status()).isEqualTo(400);
        assertThat(api.put(path, "{\"description\":\"\\u0000\"}").status()).isEqualTo(400);
        assertThat(api.put(path, "{\"example\":oops}").status()).isEqualTo(400);
        assertThat(api.put(path, "{\"example\":\"" + "x".repeat(9_999) + "\"}").json().get("detail").asString())
                .isEqualTo("the example is longer than 10000 characters");
        assertThat(names()).isEmpty();

        expect(200, api.put(path, "{\"description\":\"" + "x".repeat(500) + "\",\"example\":\"" + "x".repeat(9_998) + "\"}"));
    }

    @Test
    void theLimitHoldsWhenEverythingArrivesAtOnce() throws Exception {
        List<Integer> answers = new ArrayList<>();
        try (ExecutorService threads = Executors.newFixedThreadPool(8)) {
            List<Future<Integer>> calls = IntStream.range(0, 210)
                    .mapToObj(i -> threads.submit(() -> api.put(LIST + "/event-" + i, "{}").status())).toList();
            for (Future<Integer> call : calls) {
                answers.add(call.get());
            }
        }
        assertThat(answers).containsOnly(200, 409).filteredOn(status -> status == 200).hasSize(200);
        assertThat(names()).hasSize(200);

        // what is there already can still be changed
        expect(200, api.put(LIST + "/" + names().getFirst(), "{\"description\":\"new\"}"));
        assertThat(api.put(LIST + "/one-more", "{}").text()).contains("the limit of 200 event types is reached");
        expect(204, api.delete(LIST + "/" + names().getLast()));
        expect(200, api.put(LIST + "/one-more", "{}"));
    }
}
