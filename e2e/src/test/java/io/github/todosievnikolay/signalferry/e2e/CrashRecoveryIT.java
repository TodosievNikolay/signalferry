package io.github.todosievnikolay.signalferry.e2e;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;

/** The promise of the product: an accepted message is delivered, even if a server dies at the worst moment. */
class CrashRecoveryIT {

    private static final int MESSAGES = 2000;
    private static final int ENDPOINTS = 10;
    private static final String[] SETTINGS = {
            "--signalferry.http.total-timeout=2s", "--signalferry.dispatcher.lease=4s",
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
            AtomicInteger failovers = new AtomicInteger();
            long leasedAtTheKill;
            try (ExecutorService clients = Executors.newFixedThreadPool(16)) {
                List<Future<Void>> calls = IntStream.range(0, MESSAGES).mapToObj(i -> clients.submit(() -> {
                    accepted.add(sendLikeACarefulClient(victim, survivor, key, i, failovers));
                    return (Void) null;
                })).toList();

                while (receiver.arrivals().size() < MESSAGES / 4) {
                    Thread.sleep(5);
                }
                victim.kill();
                leasedAtTheKill = cluster.count("select count(*) from delivery where status = 'PENDING' and lease_id is not null");
                for (Future<Void> call : calls) {
                    call.get();
                }
            }

            long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
            while (cluster.count("select count(*) from delivery where status = 'PENDING'") > 0) {
                assertThat(System.nanoTime()).as("all deliveries finish in time").isLessThan(deadline);
                Thread.sleep(50);
            }

            long duplicates = receiver.arrivals().values().stream().filter(count -> count.get() > 1).count();
            System.out.printf("crash test: %d messages, %d requests in flight at the kill, %d client failovers, %d arrived twice%n",
                    accepted.size(), leasedAtTheKill, failovers.get(), duplicates);
            assertThat(failovers).as("clients had to switch to the other node").hasPositiveValue();
            assertThat(accepted).hasSize(MESSAGES);
            assertThat(receiver.arrivals().keySet()).containsExactlyInAnyOrderElementsOf(accepted);
            assertThat(receiver.invalid()).isZero();
            assertThat(cluster.count("select count(*) from delivery where status = 'SUCCEEDED'")).isEqualTo(MESSAGES);
            // sending twice is allowed, but only for requests that were in flight when the node died
            assertThat(duplicates).isLessThanOrEqualTo(leasedAtTheKill);
        }
    }

    /**
     * If the node dies during the call, the client cannot know whether the message was stored. It asks the other node
     * with the same idempotency key, which is safe in both cases.
     */
    private static String sendLikeACarefulClient(Cluster.Node first, Cluster.Node second, String key, int number,
            AtomicInteger failovers) throws Exception {
        List<Cluster.Node> order = number % 2 == 0 ? List.of(first, second) : List.of(second, first);
        for (Cluster.Node node : order) {
            try {
                HttpResponse<String> response = node.call("POST", "/v1/consumers/shop-" + number % ENDPOINTS + "/messages",
                        key, "{\"eventType\":\"order.created\",\"payload\":{\"n\":" + number + "}}",
                        "Idempotency-Key", "order-" + number);
                if (response.statusCode() == 202) {
                    return Cluster.JSON.readTree(response.body()).get("id").asString();
                }
            } catch (IOException e) {
                failovers.incrementAndGet();
            }
        }
        throw new IllegalStateException("no node accepted message " + number);
    }
}
