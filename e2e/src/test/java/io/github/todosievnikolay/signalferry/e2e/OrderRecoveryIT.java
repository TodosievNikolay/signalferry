package io.github.todosievnikolay.signalferry.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.client.Message;
import io.github.todosievnikolay.signalferry.client.SignalFerryClient;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** Messages with an ordering key keep their order while attempts fail, two servers share the work, and one of them dies. */
class OrderRecoveryIT {

    private static final int LINES = 24;
    private static final int PER_LINE = 60;
    private static final String[] SETTINGS = {
            "--signalferry.http.total-timeout=2s", "--signalferry.dispatcher.lease=4s",
            "--signalferry.retry.delays=20ms,20ms,20ms,20ms,20ms,20ms", "--signalferry.circuit.failure-threshold=1000",
            "--signalferry.dispatcher.max-in-flight-per-endpoint=20", "--signalferry.limits.messages-per-second=100000"};

    private record Place(int line, int number) {
    }

    @Test
    void neitherFailuresNorADeadNodeChangeTheOrder() throws Exception {
        try (Cluster cluster = new Cluster(); CountingReceiver receiver = new CountingReceiver(Duration.ofMillis(5))) {
            Cluster.Node victim = cluster.startNode(SETTINGS);
            Cluster.Node survivor = cluster.startNode(SETTINGS);
            String key = victim.createTenant();
            victim.json("PUT", "/v1/consumers/shop", key, "{\"name\":\"shop\"}");
            receiver.expect("shop", victim.json("POST", "/v1/consumers/shop/endpoints", key,
                    "{\"url\":\"" + receiver.url("shop") + "\"}").get("secret").asString());
            receiver.refuseEvery(10);

            List<SignalFerryClient> ferries = List.of(
                    SignalFerryClient.builder(key, victim.url(), survivor.url()).build(),
                    SignalFerryClient.builder(key, survivor.url(), victim.url()).build());
            Map<String, Place> places = new ConcurrentHashMap<>();
            try (ExecutorService applications = Executors.newFixedThreadPool(LINES)) {
                List<Future<Void>> calls = IntStream.range(0, LINES).mapToObj(line -> applications.submit(() -> {
                    for (int number = 0; number < PER_LINE; number++) {
                        Message message = Message.of("order.changed", "{\"n\":" + number + "}")
                                .withKey("order-" + line + "-" + number).withOrderingKey("order-" + line);
                        // the messages of a line take turns between the servers
                        String id = ferries.get(number % 2).send("shop", message).id().toString();
                        places.put(id, new Place(line, number));
                    }
                    return (Void) null;
                })).toList();
                while (receiver.arrivals().size() < LINES * PER_LINE / 4) {
                    Thread.sleep(5);
                }
                victim.kill();
                for (Future<Void> call : calls) {
                    call.get();
                }
            }
            long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
            while (cluster.count("select count(*) from delivery where status = 'PENDING'") > 0) {
                assertThat(System.nanoTime()).as("no line is stuck").isLessThan(deadline);
                Thread.sleep(50);
            }

            assertThat(cluster.count("select count(*) from delivery where status = 'SUCCEEDED'")).isEqualTo(LINES * PER_LINE);
            assertThat(receiver.arrivals().keySet()).containsExactlyInAnyOrderElementsOf(places.keySet());
            int[] next = new int[LINES];
            int twice = 0;
            Map<Integer, String> wrong = new HashMap<>();
            for (String id : receiver.order()) {
                Place place = places.get(id);
                if (place.number() == next[place.line()]) {
                    next[place.line()]++;
                } else if (place.number() == next[place.line()] - 1) {
                    // sent again because the dead node could not save the result, but nothing later was sent before
                    twice++;
                } else {
                    wrong.put(place.line(), place.number() + " instead of " + next[place.line()]);
                }
            }
            long refused = cluster.count("select count(*) from delivery_attempt where outcome = 'REJECTED'");
            System.out.printf("order test: %d messages in %d lines, %d refused, %d arrived twice%n", places.size(), LINES, refused, twice);
            assertThat(wrong).isEmpty();
            assertThat(refused).isPositive();
        }
    }
}
