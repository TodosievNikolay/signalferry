package io.github.todosievnikolay.signalferry.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.client.Message;
import io.github.todosievnikolay.signalferry.client.SignalFerryClient;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** The promise of the product: an accepted message is delivered, even if a server dies at the worst moment. */
class CrashRecoveryIT {

    private static final int MESSAGES = 2000;
    private static final int ENDPOINTS = 10;
    private static final int PER_ENDPOINT = 10;
    private static final String[] SETTINGS = {
            "--signalferry.http.total-timeout=2s", "--signalferry.dispatcher.lease=4s",
            "--signalferry.dispatcher.max-in-flight-per-endpoint=" + PER_ENDPOINT,
            "--signalferry.limits.messages-per-second=100000"};

    @Test
    void killingANodeInTheMiddleOfItsWorkLosesNothing() throws Exception {
        try (Cluster cluster = new Cluster(); CountingReceiver receiver = new CountingReceiver(Duration.ofMillis(30))) {
            Cluster.Node victim = cluster.startNode(SETTINGS);
            Cluster.Node survivor = cluster.startNode(SETTINGS);
            String key = victim.createTenant();
            for (int i = 0; i < ENDPOINTS; i++) {
                String name = "shop-" + i;
                victim.json("PUT", "/v1/consumers/" + name, key, "{\"name\":\"shop\"}");
                String secret = victim.json("POST", "/v1/consumers/" + name + "/endpoints", key,
                        "{\"url\":\"" + receiver.url(name) + "\"}").get("secret").asString();
                receiver.expect(name, secret);
            }

            Set<String> accepted = ConcurrentHashMap.newKeySet();
            // half of the messages go to the victim first, and after its end the client has to find the other node
            List<SignalFerryClient> ferries = List.of(
                    SignalFerryClient.builder(key, victim.url(), survivor.url()).build(),
                    SignalFerryClient.builder(key, survivor.url(), victim.url()).build());
            try (ExecutorService clients = Executors.newFixedThreadPool(16)) {
                List<Future<Void>> calls = IntStream.range(0, MESSAGES).mapToObj(i -> clients.submit(() -> {
                    Message message = Message.of("order.created", "{\"n\":" + i + "}").withKey("order-" + i);
                    accepted.add(ferries.get(i % 2).send("shop-" + i % ENDPOINTS, message).id().toString());
                    return (Void) null;
                })).toList();

                while (receiver.arrivals().size() < MESSAGES / 4) {
                    Thread.sleep(5);
                }
                victim.kill();
                for (Future<Void> call : calls) {
                    call.get();
                }
            }

            long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
            while (cluster.count("select count(*) from delivery where status = 'PENDING'") > 0) {
                assertThat(System.nanoTime()).as("all deliveries finish in time").isLessThan(deadline);
                Thread.sleep(50);
            }

            Set<String> duplicates = receiver.arrivals().entrySet().stream().filter(arrival -> arrival.getValue().get() > 1)
                    .map(Map.Entry::getKey).collect(Collectors.toSet());
            // An attempt is counted when a node takes the delivery, and its result is a row of its own. So these are the
            // deliveries that the dead node was working on, and it does not matter how late we look.
            Set<String> cutOff = Pattern.compile(",").splitAsStream(cluster.query("""
                    select coalesce(string_agg(d.message_id::text, ','), '') from delivery d
                    where d.attempt_count > (select count(*) from delivery_attempt a where a.delivery_id = d.id)"""))
                    .filter(id -> !id.isEmpty()).collect(Collectors.toSet());
            System.out.printf("crash test: %d messages, %d deliveries cut off by the kill, %d arrived twice%n",
                    accepted.size(), cutOff.size(), duplicates.size());
            assertThat(accepted).hasSize(MESSAGES);
            assertThat(receiver.arrivals().keySet()).containsExactlyInAnyOrderElementsOf(accepted);
            assertThat(receiver.invalid()).isZero();
            assertThat(cluster.count("select count(*) from delivery where status = 'SUCCEEDED'")).isEqualTo(MESSAGES);
            assertThat(cluster.count("select sum(messages)::bigint from message_count")).as("counted for the plan").isEqualTo(MESSAGES);
            // sending twice is allowed, but only for what the dead node was working on
            assertThat(cutOff).containsAll(duplicates);
            assertThat(cutOff.size()).as("no more than one node may have in flight").isLessThanOrEqualTo(ENDPOINTS * PER_ENDPOINT);
        }
    }
}
