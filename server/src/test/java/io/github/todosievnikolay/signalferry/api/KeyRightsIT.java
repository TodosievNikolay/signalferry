package io.github.todosievnikolay.signalferry.api;

import static io.github.todosievnikolay.signalferry.support.Api.expect;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.ServerTest;
import io.github.todosievnikolay.signalferry.tenant.KeyRight;
import java.time.Instant;
import java.util.EnumMap;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;

/** What a key with limits may do. */
@ServerTest
class KeyRightsIT {

    private static final Set<String> SEND = Set.of("POST /v1/consumers/{consumer}/messages", "PUT /v1/consumers/{consumer}",
            "PUT /v1/event-types/{name}");
    private static final Set<String> READ = Set.of("GET /v1/consumers", "GET /v1/consumers/{consumer}",
            "GET /v1/consumers/{consumer}/endpoints", "GET /v1/consumers/{consumer}/endpoints/{id}",
            "GET /v1/consumers/{consumer}/sources", "GET /v1/consumers/{consumer}/sources/{id}",
            "GET /v1/consumers/{consumer}/messages", "GET /v1/messages/{id}", "GET /v1/deliveries", "GET /v1/deliveries/{id}",
            "GET /v1/event-types", "GET /v1/usage", "GET /v1/notices");
    private static final Set<String> ACTIVITY = Set.of("GET /v1/activity");
    private static final Set<String> PORTAL = Set.of("POST /v1/consumers/{consumer}/portal-links",
            "DELETE /v1/consumers/{consumer}/portal-links");
    private static final Set<String> MANAGE = Set.of("PUT /v1/consumers/{consumer}", "DELETE /v1/consumers/{consumer}",
            "PUT /v1/event-types/{name}", "DELETE /v1/event-types/{name}", "POST /v1/consumers/{consumer}/endpoints",
            "PATCH /v1/consumers/{consumer}/endpoints/{id}", "DELETE /v1/consumers/{consumer}/endpoints/{id}",
            "POST /v1/consumers/{consumer}/endpoints/{id}/rotate-secret", "POST /v1/consumers/{consumer}/endpoints/{id}/test",
            "POST /v1/consumers/{consumer}/endpoints/{id}/replay-failed", "POST /v1/deliveries/{id}/retry",
            "POST /v1/deliveries/{id}/skip", "POST /v1/consumers/{consumer}/sources",
            "PUT /v1/consumers/{consumer}/sources/{id}/secret", "DELETE /v1/consumers/{consumer}/sources/{id}",
            "PUT /v1/notices", "DELETE /v1/notices");
    private static final String FOR_EVERY_KEY = "GET /v1/limits";
    private static final Set<String> ONLY_WITHOUT_LIMITS = Set.of("GET /v1/api-keys", "POST /v1/api-keys",
            "DELETE /v1/api-keys/{id}");

    @LocalServerPort
    private int port;
    @Autowired
    private JdbcClient jdbc;
    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping mappings;
    private Api api;

    @BeforeEach
    void createTenant() {
        api = Api.newTenant(port);
    }

    private JsonNode create(String rights) {
        return expect(201, api.post("/v1/api-keys", "{\"name\":\"limited\",\"rights\":" + rights + "}")).json();
    }

    private Api with(KeyRight right) {
        return new Api(port, create("[\"" + right + "\"]").get("key").asString());
    }

    /** All calls that exist, so nobody can add one without deciding here who may use it. */
    private Set<String> calls() {
        return mappings.getHandlerMethods().keySet().stream()
                .flatMap(mapping -> mapping.getPatternValues().stream().filter(path -> path.startsWith("/v1/"))
                        .flatMap(path -> mapping.getMethodsCondition().getMethods().stream().map(method -> method + " " + path)))
                .collect(Collectors.toCollection(TreeSet::new));
    }

    @Test
    void everyCallAsksForTheRightRight() {
        Map<KeyRight, Set<String>> allowed = new EnumMap<>(Map.of(KeyRight.SEND, SEND, KeyRight.READ, READ,
                KeyRight.ACTIVITY, ACTIVITY, KeyRight.PORTAL, PORTAL, KeyRight.MANAGE, MANAGE));
        assertThat(allowed).containsOnlyKeys(KeyRight.values());
        Set<String> known = new TreeSet<>(ONLY_WITHOUT_LIMITS);
        known.add(FOR_EVERY_KEY);
        allowed.values().forEach(known::addAll);
        assertThat(calls()).isEqualTo(known);

        allowed.forEach((right, calls) -> {
            Api limited = with(right);
            for (String call : known) {
                boolean expected = calls.contains(call) || call.equals(FOR_EVERY_KEY);
                Api.Response answer = call(limited, call);
                assertThat(answer.status() != 403).as(right + ": " + call + " " + answer.text()).isEqualTo(expected);
            }
        });
        for (String call : known) {
            assertThat(call(api, call).status()).as(call).isNotEqualTo(403);
        }
    }

    /** Nothing has this id and no body is right, so an allowed call answers anything but 403. */
    private static Api.Response call(Api key, String call) {
        String[] parts = call.replace("{id}", UUID.randomUUID().toString()).replace("{consumer}", "nobody")
                .replace("{name}", "a.b").split(" ");
        return switch (parts[0]) {
            case "GET" -> key.get(parts[1]);
            case "PUT" -> key.put(parts[1], "[]");
            case "POST" -> key.post(parts[1], "[]");
            case "PATCH" -> key.patch(parts[1], "[]");
            default -> key.delete(parts[1]);
        };
    }

    @Test
    void anApplicationNeedsOnlyOneRightToSend() {
        Api shop = with(KeyRight.SEND);

        expect(200, shop.put("/v1/consumers/shop-1", "{\"name\":\"Shop\"}"));
        expect(200, shop.put("/v1/event-types/order.paid", "{\"description\":\"Paid\"}"));
        UUID message = shop.send("shop-1", "order.paid", "{\"total\":1}");

        Api.Response refused = expect(403, shop.get("/v1/messages/" + message));
        assertThat(refused.json().get("detail").asString())
                .isEqualTo("this API key may not do that. It needs a key with the right READ.");
        assertThat(expect(403, shop.post("/v1/api-keys", "{\"name\":\"more\"}")).json().get("detail").asString())
                .isEqualTo("this API key may not do that. It needs a key without limits.");
        assertThat(expect(403, shop.delete("/v1/consumers/shop-1")).text()).contains("the right MANAGE");
        expect(200, api.get("/v1/messages/" + message));
    }

    @Test
    void rightsAreShownAndCanBeCombined() {
        JsonNode created = create("[\"READ\",\"SEND\",\"READ\"]");
        assertThat(created.get("rights").toString()).isEqualTo("[\"SEND\",\"READ\"]");
        Api both = new Api(port, created.get("key").asString());
        expect(200, both.put("/v1/consumers/shop-1", "{\"name\":\"Shop\"}"));
        expect(200, both.get("/v1/consumers/shop-1"));
        expect(403, both.get("/v1/api-keys"));

        JsonNode keys = expect(200, api.get("/v1/api-keys")).json();
        assertThat(keys.get(0).get("rights").toString()).isEqualTo("[\"SEND\",\"READ\"]");
        assertThat(keys.get(1).get("rights").isNull()).as("the first key of a tenant may do everything").isTrue();

        for (String wrong : new String[] {"[]", "[\"KEYS\"]", "[null]", "\"SEND\""}) {
            assertThat(api.post("/v1/api-keys", "{\"name\":\"wrong\",\"rights\":" + wrong + "}").status()).as(wrong).isEqualTo(400);
        }
        assertThat(expect(201, api.post("/v1/api-keys", "{\"name\":\"all\",\"rights\":null}")).json().get("rights").isNull()).isTrue();
    }

    @Test
    void aKeyShowsWhenItWasUsedWithoutAWriteForEveryRequest() {
        JsonNode created = create("[\"READ\"]");
        UUID id = UUID.fromString(created.get("id").asString());
        Api reader = new Api(port, created.get("key").asString());
        assertThat(expect(200, api.get("/v1/api-keys")).json().get(0).get("lastUsedAt").isNull()).isTrue();

        reader.get("/v1/consumers");
        Instant first = lastUsed();
        assertThat(first).isBetween(Instant.now().minusSeconds(20), Instant.now().plusSeconds(20));
        reader.get("/v1/consumers");
        assertThat(lastUsed()).isEqualTo(first);

        jdbc.sql("update api_key set last_used_at = now() - interval '61 seconds' where id = :id").param("id", id).update();
        reader.get("/v1/consumers");
        assertThat(lastUsed()).isAfterOrEqualTo(first);
    }

    private Instant lastUsed() {
        return Instant.parse(expect(200, api.get("/v1/api-keys")).json().get(0).get("lastUsedAt").asString());
    }

    @Test
    void theDocumentationSaysWhichRightIsNeeded() {
        JsonNode paths = expect(200, api.get("/v3/api-docs")).json().get("paths");

        assertThat(paths.at("/~1v1~1consumers~1{consumer}~1messages/post/description").asString()).endsWith("the right SEND.");
        assertThat(paths.at("/~1v1~1consumers~1{consumer}/put/description").asString()).endsWith("the right SEND or MANAGE.");
        assertThat(paths.at("/~1v1~1consumers~1{consumer}/get/description").asString()).isEqualTo("It needs a key with the right READ.");
        assertThat(paths.at("/~1v1~1api-keys/get/description").asString()).endsWith("It needs a key without limits.");
        assertThat(paths.at("/~1v1~1api-keys/get/responses").has("403")).isTrue();
        assertThat(paths.at("/~1v1~1limits/get/responses").has("403")).isFalse();
        assertThat(paths.at("/~1v1~1limits/get/description").asString()).endsWith("Every key may do it.");
        assertThat(paths.at("/~1admin~1tenants/get/description").asString()).isEqualTo("Newest first.");
    }
}
