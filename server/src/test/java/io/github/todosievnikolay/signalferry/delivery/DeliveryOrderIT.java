package io.github.todosievnikolay.signalferry.delivery;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.Api.Response;
import io.github.todosievnikolay.signalferry.support.ServerTest;
import io.github.todosievnikolay.signalferry.support.TestDatabase;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

/** Messages with an ordering key. The dispatcher is off: the test itself plays the nodes. */
@ServerTest
@TestPropertySource(properties = {"signalferry.dispatcher.enabled=false", "signalferry.dispatcher.lease=1m",
        "signalferry.dispatcher.max-in-flight-per-endpoint=20", "signalferry.dispatcher.max-in-flight-per-tenant=100",
        "signalferry.circuit.failure-threshold=1000000"})
class DeliveryOrderIT {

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
    void theNextMessageWaitsUntilTheOneBeforeHasArrived() {
        endpoint();
        UUID first = send("order-1");
        UUID second = send("order-1");
        UUID third = send("order-1");

        ClaimedDelivery delivery = claimOnly(first);
        delivered(delivery);
        delivered(claimOnly(second));
        delivered(claimOnly(third));

        assertThat(claim()).isEmpty();
        assertThat(jdbc.sql("select count(*) from delivery where blocked").query(Integer.class).single()).isZero();
    }

    @Test
    void otherKeysAndMessagesWithoutAKeyDoNotWait() {
        endpoint();
        UUID first = send("order-1");
        send("order-1");
        UUID other = send("order-2");
        UUID without = send(null);
        UUID alsoWithout = send(null);

        assertThat(claim()).extracting(ClaimedDelivery::messageId)
                .containsExactlyInAnyOrder(first, other, without, alsoWithout);
    }

    @Test
    void aSlowEndpointDoesNotHoldUpTheOthers() {
        UUID slow = endpoint();
        UUID fast = endpoint();
        send("order-1");
        UUID second = send("order-1");

        List<ClaimedDelivery> claimed = claim();
        assertThat(claimed).extracting(ClaimedDelivery::endpointId).containsExactlyInAnyOrder(slow, fast);
        delivered(claimed.stream().filter(delivery -> delivery.endpointId().equals(fast)).findFirst().orElseThrow());

        assertThat(claimOnly(second).endpointId()).isEqualTo(fast);
    }

    @Test
    void theSameKeyOfAnotherConsumerIsAnotherLine() {
        endpoint();
        send("order-1");
        api.createConsumer("other");
        api.createEndpoint("other", "https://example.com/hook");
        api.post("/v1/consumers/other/messages", message("order-1"));

        assertThat(claim()).hasSize(2);
    }

    @Test
    void theRestWaitsDuringTheRetriesAndGoesOnAfterTheLastOne() {
        endpoint();
        UUID first = send("order-1");
        UUID second = send("order-1");

        failed(claimOnly(first), Duration.ZERO);
        ClaimedDelivery again = claimOnly(first);
        assertThat(again.attemptNumber()).isEqualTo(2);
        failed(again, null);

        claimOnly(second);
    }

    @Test
    void theApiSaysWhoIsWaiting() {
        endpoint();
        UUID first = send("order-1");
        UUID second = send("order-1");

        JsonNode waiting = api.deliveryOf(second);
        assertThat(waiting.get("orderingKey").asString()).isEqualTo("order-1");
        assertThat(waiting.get("status").asString()).isEqualTo("PENDING");
        assertThat(waiting.get("blocked").asBoolean()).isTrue();
        assertThat(waiting.get("nextAttemptAt").isNull()).isTrue();
        assertThat(api.deliveryOf(first).get("blocked").asBoolean()).isFalse();
        assertThat(api.get("/v1/messages/" + first).json().get("orderingKey").asString()).isEqualTo("order-1");
        assertThat(api.deliveryOf(send(null)).get("orderingKey").isNull()).isTrue();
        // what waits is no sign of a queue that is too slow
        assertThat(queue.backlog().due()).isEqualTo(2);
    }

    @Test
    void nobodyCanSendAWaitingMessageBeforeItsTurn() {
        endpoint();
        UUID first = send("order-1");
        UUID second = send("order-1");

        Response refused = api.post("/v1/deliveries/" + id(second) + "/retry", "");

        assertThat(refused.status()).isEqualTo(409);
        assertThat(refused.text()).contains("an earlier event with the same ordering key comes first");
        claimOnly(first);
    }

    @Test
    void anEventThatWillNeverBeAcceptedCanBeSkipped() {
        endpoint();
        UUID first = send("order-1");
        UUID second = send("order-1");
        UUID third = send("order-1");
        ClaimedDelivery running = claimOnly(first);

        assertThat(api.post("/v1/deliveries/" + id(first) + "/skip", "").status()).isEqualTo(409);
        failed(running, Duration.ofHours(1));
        // skipping somebody in the middle does not change who comes first
        assertThat(api.post("/v1/deliveries/" + id(second) + "/skip", "").status()).isEqualTo(200);
        assertThat(claim()).isEmpty();
        Response skipped = api.post("/v1/deliveries/" + id(first) + "/skip", "");

        assertThat(skipped.json().get("status").asString()).isEqualTo("FAILED");
        assertThat(skipped.json().get("lastError").asString()).isEqualTo("skipped");
        assertThat(api.post("/v1/deliveries/" + id(first) + "/skip", "").status()).isEqualTo(409);
        claimOnly(third);
    }

    @Test
    void aMessageThatIsSentAgainStandsInLineToo() {
        endpoint();
        UUID first = send("order-1");
        UUID second = send("order-1");
        UUID third = send("order-1");
        delivered(claimOnly(first));
        ClaimedDelivery running = claimOnly(second);

        assertThat(api.post("/v1/deliveries/" + id(first) + "/retry", "").status()).isEqualTo(202);
        assertThat(claim()).isEmpty();
        delivered(running);

        // at its old place, so before the third
        delivered(claimOnly(first));
        delivered(claimOnly(third));
        // alone in its line, it goes at once
        assertThat(api.post("/v1/deliveries/" + id(second) + "/retry", "").status()).isEqualTo(202);
        claimOnly(second);
    }

    @Test
    void afterAnOutageEverythingGoesAgainInTheOldOrder() {
        UUID endpoint = endpoint();
        List<UUID> lost = new ArrayList<>();
        // more lines than are repaired in one transaction
        for (int line = 0; line < 201; line++) {
            for (int i = 0; i < 2; i++) {
                lost.add(send("order-" + line));
            }
        }
        jdbc.sql("update delivery set status = 'FAILED', blocked = false, completed_at = now()").update();
        UUID later = send("order-0");

        Response replayed = api.post("/v1/consumers/shop/endpoints/" + endpoint + "/replay-failed",
                "{\"since\":\"" + Instant.now().minusSeconds(600) + "\"}");

        assertThat(replayed.json().get("replayed").asInt()).isEqualTo(402);
        // the later message was the first in its line already, and all the others begin with their oldest message
        assertThat(jdbc.sql("select message_id from delivery where not blocked").query(UUID.class).list())
                .hasSize(201).contains(later).doesNotContain(lost.get(0))
                .containsAll(IntStream.range(1, 201).mapToObj(line -> lost.get(2 * line)).toList());
        jdbc.sql("delete from delivery where ordering_key <> 'order-0'").update();
        delivered(claimOnly(later));
        delivered(claimOnly(lost.get(0)));
        delivered(claimOnly(lost.get(1)));
    }

    @Test
    void anIdempotencyKeyIncludesTheOrder() {
        endpoint();
        Map<String, String> key = Map.of("Idempotency-Key", "created");

        String first = api.post("/v1/consumers/shop/messages", message("order-1"), key).json().get("id").asString();

        assertThat(api.post("/v1/consumers/shop/messages", message("order-1"), key).json().get("id").asString()).isEqualTo(first);
        assertThat(api.post("/v1/consumers/shop/messages", message("order-2"), key).status()).isEqualTo(409);
        assertThat(api.post("/v1/consumers/shop/messages", message(null), key).status()).isEqualTo(409);
        assertThat(jdbc.sql("select count(*) from delivery").query(Integer.class).single()).isEqualTo(1);
    }

    @ParameterizedTest
    @ValueSource(strings = {"\"\"", "\"a\\u0000b\"", "\"" + "x" + "\\u0000\""})
    void refusesKeysThatCannotBeStored(String key) {
        endpoint();

        assertThat(api.post("/v1/consumers/shop/messages",
                "{\"eventType\":\"a.b\",\"payload\":{},\"orderingKey\":" + key + "}").status()).isEqualTo(400);
        assertThat(api.post("/v1/consumers/shop/messages", message("x".repeat(201))).status()).isEqualTo(400);
        assertThat(api.post("/v1/consumers/shop/messages", message("заказ 17 / ü".repeat(16))).status()).isEqualTo(202);
    }

    /**
     * Eight nodes and six applications work on a few lines at the same time, every third attempt fails, and somebody
     * keeps sending finished deliveries again. No line may get stuck, and no two deliveries of a line may overlap.
     */
    @Test
    void nothingOvertakesAndNothingGetsStuckHoweverManyNodesThereAre() throws Exception {
        endpoint();
        endpoint();
        int lines = 4;
        int applications = 6;
        int each = 50;
        Set<String> running = ConcurrentHashMap.newKeySet();
        List<String> overlaps = Collections.synchronizedList(new ArrayList<>());
        List<Finished> finished = Collections.synchronizedList(new ArrayList<>());
        AtomicInteger open = new AtomicInteger(applications * each * 2);

        Callable<Void> node = () -> {
            long end = System.nanoTime() + Duration.ofSeconds(60).toNanos();
            while (open.get() > 0 && System.nanoTime() < end) {
                for (ClaimedDelivery delivery : queue.claim(5, Map.of())) {
                    String line = delivery.endpointId() + " " + delivery.line().orderingKey();
                    if (!running.add(line)) {
                        overlaps.add(line);
                    }
                    boolean good = ThreadLocalRandom.current().nextInt(3) > 0;
                    // before the result is saved, because another node may start the next one a moment later
                    if (good) {
                        finished.add(new Finished(line, delivery.messageId()));
                    }
                    running.remove(line);
                    if (good) {
                        delivered(delivery);
                        open.decrementAndGet();
                    } else {
                        failed(delivery, Duration.ZERO);
                    }
                }
            }
            return null;
        };
        Map<UUID, Sent> sent = new ConcurrentHashMap<>();
        try (ExecutorService threads = Executors.newCachedThreadPool()) {
            List<Future<Void>> results = new ArrayList<>();
            for (int i = 0; i < 8; i++) {
                results.add(threads.submit(node));
            }
            for (int application = 0; application < applications; application++) {
                int me = application;
                results.add(threads.submit(() -> {
                    for (int i = 0; i < each; i++) {
                        sent.put(send("line-" + i % lines), new Sent(me, i));
                    }
                    return null;
                }));
            }
            for (Future<Void> result : results) {
                result.get();
            }
        }

        assertThat(open).hasValue(0);
        assertThat(overlaps).isEmpty();
        assertThat(finished).hasSize(applications * each * 2);
        // what one application has sent one after the other arrives like that, in every line
        Map<String, Integer> last = new HashMap<>();
        Set<String> wrong = new HashSet<>();
        for (Finished delivery : finished) {
            Sent message = sent.get(delivery.message());
            Integer before = last.put(delivery.line() + " from " + message.application(), message.number());
            if (before != null && before > message.number()) {
                wrong.add(delivery.line() + ": " + before + " before " + message.number());
            }
        }
        assertThat(wrong).isEmpty();
        assertThat(jdbc.sql("select count(*) from delivery where status <> 'SUCCEEDED'").query(Integer.class).single()).isZero();
    }

    private record Finished(String line, UUID message) {
    }

    private record Sent(int application, int number) {
    }

    @Test
    void anEndpointCanBeDeletedWhileItsLinesMove() throws Exception {
        for (int round = 0; round < 10; round++) {
            UUID endpoint = endpoint();
            for (int i = 0; i < 10; i++) {
                send("order-1");
            }
            try (ExecutorService threads = Executors.newCachedThreadPool()) {
                Future<?> worker = threads.submit(() -> {
                    for (List<ClaimedDelivery> next = claim(); !next.isEmpty(); next = claim()) {
                        delivered(next.getFirst());
                    }
                });
                Thread.sleep(round * 3L);
                assertThat(api.delete("/v1/consumers/shop/endpoints/" + endpoint).status()).isEqualTo(204);
                worker.get();
            }
            assertThat(jdbc.sql("select count(*) from delivery").query(Integer.class).single()).isZero();
        }
    }

    // ---- helpers ----

    private UUID endpoint() {
        return api.createEndpoint("shop", "https://example.com/hook").id();
    }

    private static String message(String orderingKey) {
        return "{\"eventType\":\"a.b\",\"payload\":{}" + (orderingKey == null ? "" : ",\"orderingKey\":\"" + orderingKey + "\"") + "}";
    }

    private UUID send(String orderingKey) {
        Response response = Api.expect(202, api.post("/v1/consumers/shop/messages", message(orderingKey)));
        return UUID.fromString(response.json().get("id").asString());
    }

    private String id(UUID message) {
        return api.deliveryOf(message).get("id").asString();
    }

    private List<ClaimedDelivery> claim() {
        return queue.claim(50, Map.of());
    }

    private ClaimedDelivery claimOnly(UUID message) {
        List<ClaimedDelivery> claimed = claim();
        assertThat(claimed).extracting(ClaimedDelivery::messageId).containsExactly(message);
        return claimed.getFirst();
    }

    private void delivered(ClaimedDelivery delivery) {
        queue.complete(delivery, new AttemptResult(Outcome.DELIVERED, 200, null, "", null, Instant.now(), Duration.ofMillis(5)),
                null, Duration.ZERO);
    }

    private void failed(ClaimedDelivery delivery, Duration retryIn) {
        queue.complete(delivery, new AttemptResult(Outcome.REJECTED, 500, "the receiver answered 500", "", null, Instant.now(),
                Duration.ofMillis(5)), retryIn, Duration.ZERO);
    }
}
