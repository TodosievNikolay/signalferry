package io.github.todosievnikolay.signalferry.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.ServerTest;
import io.github.todosievnikolay.signalferry.support.TestDatabase;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

/**
 * The rules of the queue, tested without the dispatcher: the test itself plays the nodes.
 * Limits here: 4 requests per endpoint and 16 per tenant, circuit opens after 3 failures for 300 ms, lease 2 s.
 */
@ServerTest
@TestPropertySource(properties = "signalferry.dispatcher.enabled=false")
class DeliveryQueueIT {

    @LocalServerPort
    private int port;
    @Autowired
    private DeliveryQueue queue;
    @Autowired
    private JdbcClient jdbc;
    private Api api;

    @BeforeEach
    void cleanStart() {
        TestDatabase.deleteTenants(jdbc);
        api = Api.newTenant(port);
        api.createConsumer("shop");
    }

    @Test
    void severalNodesNeverGetTheSameDelivery() throws Exception {
        for (int i = 0; i < 25; i++) {
            endpoint();
        }
        for (int i = 0; i < 8; i++) {
            api.send("shop", "a.b", "{}");
        }
        // 200 deliveries; each node claims until it finds nothing
        Callable<List<UUID>> node = () -> {
            List<UUID> mine = new ArrayList<>();
            for (int empty = 0; empty < 3; ) {
                List<ClaimedDelivery> claimed = queue.claim(7, Map.of());
                claimed.forEach(delivery -> mine.add(delivery.id()));
                empty = claimed.isEmpty() ? empty + 1 : 0;
            }
            return mine;
        };

        try (ExecutorService nodes = Executors.newCachedThreadPool()) {
            List<Future<List<UUID>>> results = nodes.invokeAll(Stream.generate(() -> node).limit(8).toList());
            assertThat(results.stream().flatMap(result -> result.resultNow().stream()))
                    .hasSize(200).doesNotHaveDuplicates();
        }
    }

    @Test
    void aDeliveryOfADeadNodeComesBackAndTheOldNodeCannotOverwriteTheResult() {
        endpoint();
        UUID message = api.send("shop", "a.b", "{}");
        ClaimedDelivery first = claimOne();
        assertThat(queue.claim(10, Map.of())).isEmpty();

        await().atMost(Duration.ofSeconds(4)).until(() -> dueCount() == 1);
        ClaimedDelivery second = claimOne();

        assertThat(second.id()).isEqualTo(first.id());
        assertThat(second.attemptNumber()).isEqualTo(2);
        assertThat(complete(first, failed(500), Duration.ZERO)).isFalse();
        assertThat(complete(second, delivered(), null)).isTrue();
        assertThat(complete(second, delivered(), null)).isFalse();
        JsonNode delivery = api.deliveryOf(message);
        assertThat(delivery.get("status").asString()).isEqualTo("SUCCEEDED");
        assertThat(api.get("/v1/deliveries/" + delivery.get("id").asString()).json().get("attempts").size()).isEqualTo(1);
    }

    @Test
    void anEndpointGetsNoMoreRequestsThanItsLimit() {
        UUID endpoint = endpoint();
        for (int i = 0; i < 10; i++) {
            api.send("shop", "a.b", "{}");
        }

        assertThat(queue.claim(20, Map.of(endpoint, 3))).hasSize(1);
        assertThat(queue.claim(20, Map.of(endpoint, 4))).isEmpty();
        assertThat(queue.claim(20, Map.of())).hasSize(4);
    }

    @Test
    void aLongBacklogOfOneEndpointDoesNotBlockTheOthers() {
        UUID slow = endpoint("slow.*");
        for (int i = 0; i < 50; i++) {
            api.send("shop", "slow.event", "{}");
        }
        UUID fast = endpoint("fast.*");
        api.send("shop", "fast.event", "{}");

        assertThat(queue.claim(20, Map.of())).extracting(ClaimedDelivery::endpointId)
                .containsExactlyInAnyOrder(slow, slow, slow, slow, fast);
    }

    @Test
    void oneTenantCannotTakeAllTheSlots() {
        List<UUID> busy = Stream.generate(() -> endpoint("a.*")).limit(10).toList();
        for (int i = 0; i < 5; i++) {
            api.send("shop", "a.b", "{}");
        }

        // 40 could start: 10 endpoints with 4 requests each
        assertThat(queue.claim(100, Map.of())).hasSize(16);
        assertThat(queue.claim(100, Map.of(busy.get(0), 4, busy.get(1), 4, busy.get(2), 4, busy.get(3), 3))).hasSize(1);
        assertThat(queue.claim(100, Map.of(busy.get(0), 4, busy.get(1), 4, busy.get(2), 4, busy.get(3), 4))).isEmpty();
    }

    @Test
    void theLimitOfATenantCountsDeliveriesAndNotEmptySlots() {
        for (int i = 0; i < 10; i++) {
            endpoint("a.*");
        }
        api.send("shop", "a.b", "{}");

        // each endpoint could take 4, but has only one waiting
        assertThat(queue.claim(100, Map.of())).hasSize(10);
    }

    @Test
    void tenantsTakeTurnsHoweverLongOneOfThemHasBeenWaiting() {
        for (int i = 0; i < 10; i++) {
            endpoint("a.*");
        }
        for (int i = 0; i < 5; i++) {
            api.send("shop", "a.b", "{}");
        }
        Api quiet = Api.newTenant(port);
        quiet.createConsumer("shop");
        UUID late = quiet.createEndpoint("shop", "https://example.com/hook").id();
        quiet.send("shop", "a.b", "{}");

        // room for five only: one endpoint of each tenant comes first
        assertThat(queue.claim(5, Map.of())).extracting(ClaimedDelivery::endpointId).contains(late);
    }

    @Test
    void theCircuitOpensAfterRepeatedFailuresAndThenAllowsOneTrial() {
        UUID endpoint = endpoint();
        for (int i = 0; i < 10; i++) {
            api.send("shop", "a.b", "{}");
        }

        // four requests run at once and all fail: the third opens the circuit, the fourth must not extend it
        for (ClaimedDelivery delivery : queue.claim(20, Map.of())) {
            complete(delivery, failed(500), Duration.ofMinutes(1));
        }
        assertThat(health(endpoint).get("consecutiveFailures").asInt()).isEqualTo(3);
        assertThat(queue.claim(20, Map.of())).isEmpty();

        List<ClaimedDelivery> trial = awaitClaim();
        assertThat(trial).hasSize(1);
        complete(trial.getFirst(), failed(500), Duration.ofMinutes(1));
        assertThat(openFor(endpoint)).isBetween(Duration.ofMillis(300), Duration.ofMillis(600));

        List<ClaimedDelivery> secondTrial = awaitClaim();
        assertThat(secondTrial).hasSize(1);
        jdbc.sql("update endpoint set reported = 'FAILING' where id = :id").param("id", endpoint).update();
        complete(secondTrial.getFirst(), delivered(), null);
        assertThat(health(endpoint).get("consecutiveFailures").asInt()).isZero();
        // the next outage is worth a new email
        assertThat(jdbc.sql("select reported is null from endpoint where id = :id").param("id", endpoint)
                .query(Boolean.class).single()).isTrue();
        assertThat(queue.claim(20, Map.of())).hasSize(4);
    }

    @Test
    void retryAfterPausesTheWholeEndpoint() {
        endpoint();
        api.send("shop", "a.b", "{}");
        ClaimedDelivery delivery = claimOne();
        api.send("shop", "a.b", "{}");

        queue.complete(delivery, failed(429), Duration.ofMinutes(1), Duration.ofMillis(500));

        assertThat(queue.claim(20, Map.of())).isEmpty();
        assertThat(awaitClaim()).hasSize(1);
    }

    private List<String> switchedOff(UUID endpoint) {
        return jdbc.sql("""
                        select concat_ws(' ', actor_kind, actor_name, consumer_key, detail) from activity
                        where action = 'ENDPOINT_SWITCHED_OFF' and subject_id = :id""")
                .param("id", endpoint).query(String.class).list();
    }

    @Test
    void goneSwitchesTheEndpointOff() {
        UUID endpoint = endpoint();
        api.send("shop", "a.b", "{}");

        complete(claimOne(), failed(410), null);

        JsonNode state = api.get("/v1/consumers/shop/endpoints/" + endpoint).json();
        assertThat(state.get("status").asString()).isEqualTo("DISABLED");
        assertThat(state.get("statusReason").asString()).contains("410");
        assertThat(switchedOff(endpoint)).containsExactly("SYSTEM SignalFerry shop the receiver answered 410 Gone");
        JsonNode next = api.post("/v1/consumers/shop/messages", "{\"eventType\":\"a.b\",\"payload\":{}}").json();
        assertThat(next.get("deliveries").asInt()).isZero();
    }

    @Test
    void anEndpointThatFailsForTooLongIsSwitchedOff() {
        UUID endpoint = endpoint();
        api.send("shop", "a.b", "{}");
        jdbc.sql("update endpoint set failing_since = now() - interval '61 minutes'").update();

        complete(claimOne(), failed(500), Duration.ZERO);

        assertThat(api.get("/v1/consumers/shop/endpoints/" + endpoint).json().get("status").asString())
                .isEqualTo("DISABLED");
        assertThat(switchedOff(endpoint)).containsExactly("SYSTEM SignalFerry shop the receiver has been failing for too long");
        // switching it on again forgets the past and continues with what was waiting
        api.patch("/v1/consumers/shop/endpoints/" + endpoint, "{\"status\":\"ACTIVE\"}");
        assertThat(health(endpoint).get("failingSince").isNull()).isTrue();
        assertThat(queue.claim(20, Map.of())).hasSize(1);
    }

    @Test
    void aPausedEndpointKeepsItsMessages() {
        UUID endpoint = endpoint();
        api.patch("/v1/consumers/shop/endpoints/" + endpoint, "{\"status\":\"PAUSED\"}");
        api.send("shop", "a.b", "{}");
        assertThat(queue.claim(20, Map.of())).isEmpty();

        api.patch("/v1/consumers/shop/endpoints/" + endpoint, "{\"status\":\"ACTIVE\"}");
        assertThat(queue.claim(20, Map.of())).hasSize(1);
    }

    @Test
    void anInternalErrorDoesNotCountAgainstTheEndpoint() {
        UUID endpoint = endpoint();
        api.send("shop", "a.b", "{}");

        complete(claimOne(), new AttemptResult(Outcome.INTERNAL_ERROR, null, "internal error", null, null,
                Instant.now(), Duration.ZERO), Duration.ZERO);

        assertThat(health(endpoint).get("consecutiveFailures").asInt()).isZero();
    }

    @Test
    void aDeletedEndpointDoesNotBreakARunningRequest() {
        UUID endpoint = endpoint();
        api.send("shop", "a.b", "{}");
        ClaimedDelivery delivery = claimOne();

        api.delete("/v1/consumers/shop/endpoints/" + endpoint);

        assertThat(complete(delivery, delivered(), null)).isFalse();
    }

    @Test
    void aManualRetryIsRefusedWhileARequestIsRunning() {
        endpoint();
        String id = api.deliveryOf(api.send("shop", "a.b", "{}")).get("id").asString();
        ClaimedDelivery delivery = claimOne();

        assertThat(api.post("/v1/deliveries/" + id + "/retry", "").status()).isEqualTo(409);
        complete(delivery, failed(500), Duration.ofHours(1));
        assertThat(api.post("/v1/deliveries/" + id + "/retry", "").status()).isEqualTo(202);
        assertThat(claimOne()).satisfies(retried -> {
            assertThat(retried.attemptNumber()).isEqualTo(2);
            assertThat(retried.roundAttempts()).isEqualTo(1);
        });
    }

    // ---- helpers ----

    private UUID endpoint(String... eventTypes) {
        return api.createEndpoint("shop", "https://example.com/hook", eventTypes).id();
    }

    private ClaimedDelivery claimOne() {
        List<ClaimedDelivery> claimed = queue.claim(1, Map.of());
        assertThat(claimed).hasSize(1);
        return claimed.getFirst();
    }

    private List<ClaimedDelivery> awaitClaim() {
        return await().atMost(Duration.ofSeconds(3)).pollInterval(Duration.ofMillis(20))
                .until(() -> queue.claim(20, Map.of()), claimed -> !claimed.isEmpty());
    }

    private boolean complete(ClaimedDelivery delivery, AttemptResult result, Duration retryIn) {
        return queue.complete(delivery, result, retryIn, Duration.ZERO);
    }

    private long dueCount() {
        return queue.backlog().due();
    }

    private JsonNode health(UUID endpoint) {
        return api.get("/v1/consumers/shop/endpoints/" + endpoint).json().get("health");
    }

    private Duration openFor(UUID endpoint) {
        return Duration.ofMillis(jdbc.sql("""
                        select (extract(epoch from circuit_open_until - now()) * 1000)::bigint from endpoint
                        where id = :id""").param("id", endpoint).query(Long.class).single());
    }

    private static AttemptResult delivered() {
        return new AttemptResult(Outcome.DELIVERED, 200, null, "", null, Instant.now(), Duration.ofMillis(5));
    }

    private static AttemptResult failed(int status) {
        return new AttemptResult(Outcome.REJECTED, status, "the receiver answered " + status, "", null, Instant.now(),
                Duration.ofMillis(5));
    }
}
