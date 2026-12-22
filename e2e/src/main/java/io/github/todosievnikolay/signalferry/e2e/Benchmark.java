package io.github.todosievnikolay.signalferry.e2e;

import java.sql.SQLException;
import java.time.Duration;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;

/**
 * Measures one server node. Clients, server, PostgreSQL and receiver share one computer, so the numbers are a lower
 * bound for the software and say nothing about a network. Takes about a minute.
 */
public final class Benchmark {

    private static final int ENDPOINTS = 50;
    private static final int CLIENTS = 64;
    private static final Duration RECEIVER_WORK = Duration.ofMillis(20);
    private static final Duration PHASE = Duration.ofSeconds(15);
    private static final int STEADY_RATE = 200;
    private static final Duration DRAIN_LIMIT = Duration.ofSeconds(45);

    private final Cluster cluster;
    private final CountingReceiver receiver;
    private final Cluster.Node node;
    private final String key;

    private Benchmark(Cluster cluster, CountingReceiver receiver) throws Exception {
        this.cluster = cluster;
        this.receiver = receiver;
        this.node = cluster.startNode();
        this.key = node.createTenant();
        for (int i = 0; i < ENDPOINTS; i++) {
            String name = "shop-" + i;
            node.json("PUT", "/v1/consumers/" + name, key, "{\"name\":\"shop\"}");
            receiver.expect(name, node.json("POST", "/v1/consumers/" + name + "/endpoints", key,
                    "{\"url\":\"" + receiver.url(name) + "\"}").get("secret").asString());
        }
    }

    public static void main(String[] args) throws Exception {
        try (Cluster cluster = new Cluster(); CountingReceiver receiver = new CountingReceiver(RECEIVER_WORK)) {
            System.out.printf("fsync=%s synchronous_commit=%s, %d endpoints, receiver answers after %d ms%n",
                    cluster.query("show fsync"), cluster.query("show synchronous_commit"), ENDPOINTS, RECEIVER_WORK.toMillis());
            Benchmark benchmark = new Benchmark(cluster, receiver);
            benchmark.warmUp();
            benchmark.steadyLoad();
            benchmark.fullSpeed();
            System.out.println("failed attempts: " + benchmark.failures());
        }
    }

    private void warmUp() throws Exception {
        sendForAWhile(Duration.ofSeconds(8));
        drain();
        receiver.reset();
    }

    /** What a customer notices on a normal day: the time from the API call to the arrival of the webhook. */
    private void steadyLoad() throws Exception {
        int messages = (int) (STEADY_RATE * PHASE.toSeconds());
        try (ExecutorService clients = Executors.newCachedThreadPool()) {
            long start = System.nanoTime();
            for (int i = 0; i < messages; i++) {
                long sleep = start + i * 1_000_000_000L / STEADY_RATE - System.nanoTime();
                if (sleep > 0) {
                    Thread.sleep(Duration.ofNanos(sleep));
                }
                int number = i;
                clients.submit(() -> send(number));
            }
        }
        drain();
        check(messages);
        long[] latencies = receiver.latencies();
        System.out.printf("steady %d/s: %d messages, latency p50 %d ms, p95 %d ms, p99 %d ms, max %d ms%n",
                STEADY_RATE, messages, percentile(latencies, 50), percentile(latencies, 95), percentile(latencies, 99),
                latencies[latencies.length - 1]);
        receiver.reset();
    }

    private void fullSpeed() throws Exception {
        long start = System.nanoTime();
        int messages = sendForAWhile(PHASE);
        double sending = seconds(start);
        int arrivedMeanwhile = receiver.arrivals().size();
        drain();
        double total = seconds(start);
        check(messages);
        System.out.printf("full speed: %.0f messages/s accepted, %.0f/s delivered meanwhile, %.0f/s delivered overall, "
                + "backlog of %d worked off in %.1f s%n", messages / sending, arrivedMeanwhile / sending, messages / total,
                messages - arrivedMeanwhile, total - sending);
    }

    private String failures() throws SQLException {
        return cluster.query("""
                select coalesce(string_agg(n || ' x ' || error, ', '), 'none') from (
                    select error, count(*) as n from delivery_attempt where outcome <> 'DELIVERED' group by error) t""");
    }

    private int sendForAWhile(Duration duration) throws Exception {
        AtomicInteger sent = new AtomicInteger();
        Semaphore failures = new Semaphore(0);
        long end = System.nanoTime() + duration.toNanos();
        try (ExecutorService clients = Executors.newFixedThreadPool(CLIENTS)) {
            for (int i = 0; i < CLIENTS; i++) {
                clients.submit(() -> {
                    try {
                        while (System.nanoTime() < end) {
                            send(sent.getAndIncrement());
                        }
                    } catch (Exception e) {
                        failures.release();
                        throw e;
                    }
                    return null;
                });
            }
        }
        if (failures.availablePermits() > 0) {
            throw new IllegalStateException(failures.availablePermits() + " clients failed");
        }
        return sent.get();
    }

    private Void send(int number) throws Exception {
        node.json("POST", "/v1/consumers/shop-" + number % ENDPOINTS + "/messages", key,
                "{\"eventType\":\"order.created\",\"payload\":{\"orderId\":" + number
                        + ",\"total\":49.90,\"currency\":\"EUR\",\"customer\":\"jan@example.com\"}}");
        return null;
    }

    private void drain() throws Exception {
        long deadline = System.nanoTime() + DRAIN_LIMIT.toNanos();
        while (cluster.count("select count(*) from (select 1 from delivery where status = 'PENDING' limit 1) t") > 0) {
            if (System.nanoTime() > deadline) {
                throw new IllegalStateException("deliveries are still pending; failed attempts: " + failures());
            }
            Thread.sleep(20);
        }
    }

    private void check(int messages) {
        if (receiver.arrivals().size() != messages || receiver.invalid() > 0) {
            throw new IllegalStateException("sent " + messages + " but " + receiver.arrivals().size() + " arrived, "
                    + receiver.invalid() + " with a wrong signature");
        }
    }

    private static double seconds(long start) {
        return (System.nanoTime() - start) / 1e9;
    }

    private static long percentile(long[] sorted, int percent) {
        return sorted[Math.min(sorted.length - 1, sorted.length * percent / 100)];
    }
}
