package io.github.todosievnikolay.signalferry.e2e;

import java.sql.SQLException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.IntFunction;
import java.util.function.IntPredicate;
import tools.jackson.databind.JsonNode;

/**
 * Measures one server node. Clients, server, PostgreSQL and receiver share one computer, so the numbers are a lower
 * bound for the software and say nothing about a network. Takes about two minutes.
 */
public final class Benchmark {

    private static final int ENDPOINTS = 50;
    private static final int CLIENTS = 64;
    private static final Duration RECEIVER_WORK = Duration.ofMillis(20);
    private static final Duration PHASE = Duration.ofSeconds(15);
    private static final int STEADY_RATE = 200;
    private static final Duration DRAIN_LIMIT = Duration.ofSeconds(45);
    private static final int OLD_MESSAGES = 150_000;
    /** A multiple of the endpoints, so all messages of a line go to the same one. */
    private static final int LINES = 5_000;

    /** What Slack would get, and the time from which the receiver calculates the latency. */
    private static final String TEMPLATE = """
            {"timestamp": "{{ timestamp }}", "text": "{{ type }}", "blocks": [{"type": "section", "text": {"type": "plain_text",
                "text": "Order {{ data.orderId }}: {{ data.total }} {{ data.currency }} from {{ data.customer ?? 'somebody' }}"}}]}""";

    private final Cluster cluster;
    private final CountingReceiver receiver;
    private final Cluster.Node node;
    private final String key;
    private final List<String> endpoints = new ArrayList<>();

    private Benchmark(Cluster cluster, CountingReceiver receiver) throws Exception {
        this.cluster = cluster;
        this.receiver = receiver;
        // one tenant sends everything here, and the clean-up has to notice old messages quickly
        this.node = cluster.startNode("--signalferry.limits.messages-per-second=1000000", "--signalferry.clean-up.every=1s");
        this.key = node.createTenant();
        for (int i = 0; i < ENDPOINTS; i++) {
            String name = "shop-" + i;
            node.json("PUT", "/v1/consumers/" + name, key, "{\"name\":\"shop\"}");
            JsonNode created = node.json("POST", "/v1/consumers/" + name + "/endpoints", key,
                    "{\"url\":\"" + receiver.url(name) + "\"}");
            receiver.expect(name, created.get("secret").asString());
            endpoints.add("/v1/consumers/" + name + "/endpoints/" + created.get("endpoint").get("id").asString());
        }
    }

    public static void main(String[] args) throws Exception {
        try (Cluster cluster = new Cluster(); CountingReceiver receiver = new CountingReceiver(RECEIVER_WORK)) {
            System.out.printf("fsync=%s synchronous_commit=%s, %d endpoints, receiver answers after %d ms%n",
                    cluster.query("show fsync"), cluster.query("show synchronous_commit"), ENDPOINTS, RECEIVER_WORK.toMillis());
            Benchmark benchmark = new Benchmark(cluster, receiver);
            benchmark.warmUp();
            benchmark.steadyLoad("steady", sent -> sent < STEADY_RATE * PHASE.toSeconds());
            benchmark.fullSpeed("full speed", number -> null);
            benchmark.fullSpeed("full speed in %d lines".formatted(LINES), number -> "order-" + number % LINES);
            benchmark.template(TEMPLATE);
            benchmark.fullSpeed("full speed with templates", number -> null);
            benchmark.template("null");
            benchmark.cleanUp();
            System.out.println("failed attempts: " + benchmark.failures());
        }
    }

    private void template(String template) throws Exception {
        for (String endpoint : endpoints) {
            node.json("PATCH", endpoint, key, "{\"template\":" + template + "}");
        }
    }

    private void warmUp() throws Exception {
        sendForAWhile(Duration.ofSeconds(8), number -> null);
        drain();
        receiver.reset();
    }

    /** What a customer notices on a normal day: the time from the API call to the arrival of the webhook. */
    private void steadyLoad(String name, IntPredicate goOn) throws Exception {
        int messages = 0;
        Queue<String> refused = new ConcurrentLinkedQueue<>();
        try (ExecutorService clients = Executors.newCachedThreadPool()) {
            long start = System.nanoTime();
            for (; goOn.test(messages); messages++) {
                long sleep = start + messages * 1_000_000_000L / STEADY_RATE - System.nanoTime();
                if (sleep > 0) {
                    Thread.sleep(Duration.ofNanos(sleep));
                }
                int number = messages;
                clients.submit(() -> {
                    try {
                        send(number, null);
                    } catch (Exception e) {
                        refused.add(e.toString());
                    }
                });
            }
        }
        if (!refused.isEmpty()) {
            throw new IllegalStateException(refused.size() + " of " + messages + " messages were not accepted, for example "
                    + refused.peek());
        }
        drain();
        check(messages);
        long[] latencies = receiver.latencies();
        System.out.printf("%s %d/s: %d messages, latency p50 %d ms, p95 %d ms, p99 %d ms, max %d ms%n",
                name, STEADY_RATE, messages, percentile(latencies, 50), percentile(latencies, 95), percentile(latencies, 99),
                latencies[latencies.length - 1]);
        receiver.reset();
    }

    private void fullSpeed(String name, IntFunction<String> orderingKey) throws Exception {
        long start = System.nanoTime();
        int messages = sendForAWhile(PHASE, orderingKey);
        double sending = seconds(start);
        int arrivedMeanwhile = receiver.arrivals().size();
        drain();
        double total = seconds(start);
        check(messages);
        System.out.printf("%s: %.0f messages/s accepted, %.0f/s delivered meanwhile, %.0f/s delivered overall, "
                + "backlog of %d worked off in %.1f s%n", name, messages / sending, arrivedMeanwhile / sending, messages / total,
                messages - arrivedMeanwhile, total - sending);
        receiver.reset();
    }

    /** Deletes a pile of old messages while new ones keep coming. */
    private void cleanUp() throws Exception {
        cluster.execute("""
                create temp table old as
                    select n, uuidv7(interval '-40 days' + n * interval '1 second') as message, uuidv7() as delivery
                    from generate_series(1, %d) n;
                create temp table target as
                    select row_number() over () - 1 as n, id as endpoint, consumer_id, tenant_id from endpoint;
                insert into message (id, tenant_id, consumer_id, event_type, body, request_hash)
                    select message, tenant_id, consumer_id, 'order.created', repeat('x', 600), sha256('x')
                    from old join target on target.n = old.n %% %d;
                insert into delivery (id, tenant_id, message_id, endpoint_id, status, attempt_count)
                    select delivery, tenant_id, message, endpoint, 'SUCCEEDED', 1
                    from old join target on target.n = old.n %% %2$d;
                insert into delivery_attempt (id, delivery_id, number, outcome, status_code, duration_ms, started_at)
                    select uuidv7(), delivery, 1, 'DELIVERED', 200, 20, now() from old""".formatted(OLD_MESSAGES, ENDPOINTS));
        long start = System.nanoTime();
        AtomicLong doneAfter = new AtomicLong();
        Thread watcher = Thread.ofPlatform().start(() -> {
            try {
                while (cluster.count("select count(*) from (select 1 from message where id < uuidv7(interval '-30 days') limit 1) t") > 0) {
                    Thread.sleep(50);
                }
                doneAfter.set(System.nanoTime() - start);
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        });
        steadyLoad("steady during the clean-up", sent -> watcher.isAlive());
        if (doneAfter.get() == 0) {
            throw new IllegalStateException("the clean-up could not be watched");
        }
        System.out.printf("clean-up: %d old messages deleted in %.1f s, %.0f/s%n", OLD_MESSAGES, doneAfter.get() / 1e9,
                OLD_MESSAGES / (doneAfter.get() / 1e9));
    }

    private String failures() throws SQLException {
        return cluster.query("""
                select coalesce(string_agg(n || ' x ' || error, ', '), 'none') from (
                    select error, count(*) as n from delivery_attempt where outcome <> 'DELIVERED' group by error) t""");
    }

    private int sendForAWhile(Duration duration, IntFunction<String> orderingKey) throws Exception {
        AtomicInteger sent = new AtomicInteger();
        Semaphore failures = new Semaphore(0);
        long end = System.nanoTime() + duration.toNanos();
        try (ExecutorService clients = Executors.newFixedThreadPool(CLIENTS)) {
            for (int i = 0; i < CLIENTS; i++) {
                clients.submit(() -> {
                    try {
                        while (System.nanoTime() < end) {
                            int number = sent.getAndIncrement();
                            send(number, orderingKey.apply(number));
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

    private void send(int number, String orderingKey) throws Exception {
        node.json("POST", "/v1/consumers/shop-" + number % ENDPOINTS + "/messages", key,
                "{\"eventType\":\"order.created\",\"payload\":{\"orderId\":" + number
                        + ",\"total\":49.90,\"currency\":\"EUR\",\"customer\":\"jan@example.com\"}"
                        + (orderingKey == null ? "" : ",\"orderingKey\":\"" + orderingKey + "\"") + "}");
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
