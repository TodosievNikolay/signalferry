package io.github.todosievnikolay.signalferry.endpoint;

import static io.github.todosievnikolay.signalferry.support.Api.expect;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.ServerTest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.boot.test.web.server.LocalServerPort;
import tools.jackson.databind.JsonNode;

/** Which endpoints get an event because of its content. */
@ServerTest
class EndpointConditionsIT {

    private static final String ENDPOINTS = "/v1/consumers/shop/endpoints";
    private static final String POLAND = "[{\"field\":\"data.country\",\"operator\":\"EQUALS\",\"values\":[\"PL\"]}]";

    @LocalServerPort
    private int port;
    private Api api;

    @BeforeEach
    void createTenant() {
        api = Api.newTenant(port);
        api.createConsumer("shop");
    }

    private String create(String types, String conditions) {
        JsonNode created = expect(201, api.post(ENDPOINTS, "{\"url\":\"https://example.com/hooks\",\"eventTypes\":" + types
                + ",\"conditions\":" + conditions + "}")).json();
        return ENDPOINTS + "/" + created.at("/endpoint/id").asString();
    }

    private int deliveries(String type, String payload) {
        return expect(202, api.post("/v1/consumers/shop/messages", "{\"eventType\":\"" + type + "\",\"payload\":" + payload + "}"))
                .json().get("deliveries").asInt();
    }

    @Test
    void onlyEventsWithTheRightContentAreSent() {
        String path = create("[\"order.*\"]", POLAND);
        create("[]", "[{\"field\":\"data.total\",\"operator\":\"AT_LEAST\",\"values\":[\"100\"]},"
                + "{\"field\":\"data.items.*.sku\",\"operator\":\"STARTS_WITH\",\"values\":[\"A\",\"B\"]}]");
        create("[]", "null");

        assertThat(deliveries("order.paid", "{\"country\":\"PL\"}")).isEqualTo(2);
        assertThat(deliveries("order.paid", "{\"country\":\"DE\"}")).isEqualTo(1);
        assertThat(deliveries("invoice.paid", "{\"country\":\"PL\"}")).as("the types count as well").isEqualTo(1);
        assertThat(deliveries("order.paid", "{\"country\":\"PL\",\"total\":100.0,\"items\":[{\"sku\":\"C\"},{\"sku\":\"B1\"}]}")).isEqualTo(3);

        expect(200, api.patch(path, "{\"conditions\":[]}"));
        assertThat(deliveries("order.paid", "{\"country\":\"DE\"}")).isEqualTo(2);
    }

    @Test
    void anEventForNobodyIsAcceptedAndNotSentLater() {
        String path = create("[]", POLAND);

        JsonNode accepted = expect(202, api.post("/v1/consumers/shop/messages",
                "{\"eventType\":\"order.paid\",\"payload\":{\"country\":\"DE\"},\"orderingKey\":\"order-1\"}", Map.of("Idempotency-Key", "k1"))).json();
        assertThat(accepted.get("deliveries").asInt()).isZero();
        expect(200, api.patch(path, "{\"conditions\":[]}"));

        Api.Response again = api.post("/v1/consumers/shop/messages",
                "{\"eventType\":\"order.paid\",\"payload\":{\"country\":\"DE\"},\"orderingKey\":\"order-1\"}", Map.of("Idempotency-Key", "k1"));
        assertThat(again.json().get("deliveries").asInt()).as("the same event stays the same").isZero();
        UUID message = UUID.fromString(accepted.get("id").asString());
        assertThat(expect(200, api.get("/v1/deliveries?messageId=" + message)).json().get("data")).isEmpty();
    }

    @Test
    void theApiShowsAndChangesThem() {
        String path = create("[]", POLAND);
        JsonNode poland = api.get(path).json().get("conditions");
        assertThat(poland.toString()).isEqualTo(POLAND);

        assertThat(expect(200, api.patch(path, "{\"description\":\"new\"}")).json().get("conditions")).isEqualTo(poland);
        assertThat(expect(200, api.patch(path, "{\"conditions\":[{\"field\":\"data.note\",\"operator\":\"EXISTS\"}]}")).json().get("conditions").toString())
                .isEqualTo("[{\"field\":\"data.note\",\"operator\":\"EXISTS\",\"values\":[]}]");
        assertThat(expect(200, api.patch(path, "{\"conditions\":[]}")).json().get("conditions")).isEmpty();
        assertThat(expect(200, api.patch(path, "{\"conditions\":" + POLAND + "}")).json().get("conditions")).isEqualTo(poland);

        List<String> details = api.get("/v1/activity").json().get("data").valueStream().map(entry -> entry.path("detail").asString(""))
                .filter(text -> text.contains("conditions")).toList();
        assertThat(details).containsExactly("conditions added", "conditions removed", "conditions changed");
    }

    @Test
    void aTestIgnoresThem() {
        String path = create("[\"never\"]", POLAND);

        UUID delivery = UUID.fromString(expect(202, api.post(path + "/test", null)).json().get("deliveryId").asString());

        assertThat(expect(200, api.get("/v1/deliveries/" + delivery)).json().at("/delivery/id").asString()).isEqualTo(delivery.toString());
    }

    @ParameterizedTest
    @CsvSource(delimiter = '|', quoteCharacter = '`', textBlock = """
            [{"field":"country","operator":"EQUALS","values":["PL"]}]             | has to start with data.
            [{"field":"data.country","operator":"EQUALS"}]                        | the condition for data.country needs a value
            [{"field":"data.total","operator":"AT_MOST","values":["many"]}]       | is not a number
            [{"field":"data.total","operator":"BETWEEN","values":["1"]}]          | "conditions[0].operator":"has to be one of EQUALS, NOT_EQUALS, CONTAINS,
            [{"operator":"EQUALS","values":["1"]}]                                | "conditions[0].field":"must not be null"
            [{"field":"data.total","values":["1"]}]                               | "conditions[0].operator":"must not be null"
            [{"field":"data.total","operator":"EQUALS","values":[null]}]          | values
            [null]                                                                | conditions
            """)
    void aMistakeIsRefused(String conditions, String reason) {
        String path = create("[]", POLAND);

        for (Api.Response answer : List.of(api.patch(path, "{\"conditions\":" + conditions + "}"),
                api.post(ENDPOINTS, "{\"url\":\"https://example.com\",\"conditions\":" + conditions + "}"))) {
            assertThat(expect(400, answer).text()).contains(reason);
        }
        assertThat(api.get(path).json().get("conditions").toString()).isEqualTo(POLAND);
        assertThat(api.get(ENDPOINTS).json().get("data")).hasSize(1);
    }
}
