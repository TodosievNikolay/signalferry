package io.github.todosievnikolay.signalferry.e2e;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Duration;
import java.util.List;
import java.util.Set;
import java.util.concurrent.Callable;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

/** Replaces the master key exactly as the README says, while clients keep sending: nobody may notice anything. */
class MasterKeyRotationIT {

    private static final String OLD = "AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=";
    private static final String NEW = "//79/Pv6+fj39vX08/Lx8O/u7ezr6uno5+bl5OPi4eA=";
    private static final int ENDPOINTS = 10;
    private static final Duration PAUSE = Duration.ofMillis(20);

    private static Cluster.Node start(Cluster cluster, String masterKey, String others) throws Exception {
        return cluster.startNode("--signalferry.http.total-timeout=2s", "--signalferry.dispatcher.lease=4s",
                "--signalferry.master-key=" + masterKey, "--signalferry.other-master-keys=" + others);
    }

    @Test
    void replacingTheMasterKeyInterruptsNothing() throws Exception {
        try (Cluster cluster = new Cluster(); CountingReceiver receiver = new CountingReceiver(Duration.ofMillis(10));
                ExecutorService threads = Executors.newCachedThreadPool()) {
            Cluster.Node first = start(cluster, OLD, "");
            String key = first.createTenant();
            for (int i = 0; i < ENDPOINTS; i++) {
                String name = "shop-" + i;
                first.json("PUT", "/v1/consumers/" + name, key, "{\"name\":\"shop\"}");
                receiver.expect(name, first.json("POST", "/v1/consumers/" + name + "/endpoints", key,
                        "{\"url\":\"" + receiver.url(name) + "\"}").get("secret").asString());
            }

            // the load balancer: only nodes that are ready, and never one that is about to stop
            List<Cluster.Node> nodes = new CopyOnWriteArrayList<>(List.of(first));
            AtomicBoolean finished = new AtomicBoolean();
            Set<String> accepted = ConcurrentHashMap.newKeySet();
            AtomicInteger failovers = new AtomicInteger();
            Future<Integer> client = threads.submit(() -> {
                int number = 0;
                for (; !finished.get(); number++) {
                    List<Cluster.Node> ready = List.copyOf(nodes);
                    accepted.add(Cluster.send(number % 2 == 0 ? ready : ready.reversed(), key, "shop-" + number % ENDPOINTS,
                            number, failovers));
                    Thread.sleep(PAUSE);
                }
                return number;
            });

            // 1. every node learns to read the new key
            replace(nodes, () -> start(cluster, OLD, NEW), () -> start(cluster, OLD, NEW), threads);
            // 2. one node after the other starts to encrypt with it, so for a while both keys are in use
            nodes.add(start(cluster, NEW, OLD));
            awaitNewKeyEverywhere(nodes.getLast());
            retire(nodes);
            nodes.add(start(cluster, NEW, OLD));
            retire(nodes);
            awaitNewKeyEverywhere(nodes.getLast());
            // 3. the old key disappears
            Future<?> refused = threads.submit(() -> assertThatThrownBy(() -> start(cluster, OLD, ""))
                    .as("a forgotten node does not start with the old key").hasMessageContaining("SIGNALFERRY_OTHER_MASTER_KEYS"));
            replace(nodes, () -> start(cluster, NEW, ""), () -> start(cluster, NEW, ""), threads);
            refused.get();

            finished.set(true);
            int sent = client.get();
            assertThat(cluster.count("select count(*) from delivery_attempt where outcome = 'INTERNAL_ERROR'"))
                    .as("attempts without a readable secret").isZero();
            long deadline = System.nanoTime() + Duration.ofSeconds(30).toNanos();
            while (cluster.count("select count(*) from delivery where status = 'PENDING'") > 0) {
                assertThat(System.nanoTime()).as("all deliveries finish in time").isLessThan(deadline);
                Thread.sleep(50);
            }
            System.out.printf("master key test: %d messages during the replacement, %d client failovers%n", sent, failovers.get());
            assertThat(sent).isGreaterThan(200);
            assertThat(accepted).hasSize(sent);
            assertThat(receiver.arrivals().keySet()).containsExactlyInAnyOrderElementsOf(accepted);
            assertThat(receiver.invalid()).as("wrong signatures").isZero();
        }
    }

    private static void awaitNewKeyEverywhere(Cluster.Node node) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
        while (node.valuesWithOtherMasterKeys() > 0) {
            assertThat(System.nanoTime()).as("everything is encrypted again in time").isLessThan(deadline);
            Thread.sleep(50);
        }
    }

    /** New nodes first, then the old ones go. */
    private static void replace(List<Cluster.Node> nodes, Callable<Cluster.Node> one, Callable<Cluster.Node> two,
            ExecutorService threads) throws Exception {
        List<Cluster.Node> old = List.copyOf(nodes);
        for (Future<Cluster.Node> node : threads.invokeAll(List.of(one, two))) {
            nodes.add(node.get());
        }
        for (int i = 0; i < old.size(); i++) {
            retire(nodes);
        }
    }

    private static void retire(List<Cluster.Node> nodes) throws InterruptedException {
        Cluster.Node oldest = nodes.removeFirst();
        // the call that is on its way
        Thread.sleep(PAUSE.multipliedBy(5));
        oldest.stop();
    }
}
