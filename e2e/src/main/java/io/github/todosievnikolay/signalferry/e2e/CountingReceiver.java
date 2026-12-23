package io.github.todosievnikolay.signalferry.e2e;

import com.sun.net.httpserver.HttpServer;
import io.github.todosievnikolay.signalferry.signature.SigningSecret;
import io.github.todosievnikolay.signalferry.signature.WebhookVerificationException;
import io.github.todosievnikolay.signalferry.signature.WebhookVerifier;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Queue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.LongAdder;

/** Checks every signature and counts how often each webhook arrives. */
public final class CountingReceiver implements AutoCloseable {

    private final HttpServer server;
    private final ExecutorService threads = Executors.newCachedThreadPool();
    private final Map<String, WebhookVerifier> verifiers = new ConcurrentHashMap<>();
    private final Map<String, AtomicInteger> arrivals = new ConcurrentHashMap<>();
    private final Queue<Long> latencies = new ConcurrentLinkedQueue<>();
    private final LongAdder invalid = new LongAdder();

    public CountingReceiver(Duration workTime) throws IOException {
        server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 1024);
        server.setExecutor(threads);
        server.createContext("/", exchange -> {
            try (exchange) {
                Instant arrived = Instant.now();
                byte[] body = exchange.getRequestBody().readAllBytes();
                var headers = exchange.getRequestHeaders();
                String id = headers.getFirst("webhook-id");
                WebhookVerifier verifier = verifiers.get(exchange.getRequestURI().getPath());
                if (verifier == null) {
                    exchange.sendResponseHeaders(503, -1);
                    return;
                }
                verifier.verify(id, headers.getFirst("webhook-timestamp"),
                        headers.getFirst("webhook-signature"), body);
                if (arrivals.computeIfAbsent(id, key -> new AtomicInteger()).incrementAndGet() == 1) {
                    Instant created = Instant.parse(Cluster.JSON.readTree(body).get("timestamp").asString());
                    latencies.add(Duration.between(created, arrived).toMillis());
                }
                Thread.sleep(workTime);
                exchange.sendResponseHeaders(204, -1);
            } catch (WebhookVerificationException e) {
                invalid.increment();
                exchange.sendResponseHeaders(401, -1);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        server.start();
    }

    /** Every endpoint has its own path, because every endpoint has its own secret. */
    public String url(String name) {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/" + name;
    }

    /** Until then the endpoint is like a receiver that is down. */
    public void expect(String name, String secret) {
        verifiers.put("/" + name, new WebhookVerifier(SigningSecret.parse(secret)));
    }

    public Map<String, AtomicInteger> arrivals() {
        return arrivals;
    }

    public long invalid() {
        return invalid.sum();
    }

    /** Milliseconds from the creation of a message to its first arrival, sorted. */
    public long[] latencies() {
        return latencies.stream().mapToLong(Long::longValue).sorted().toArray();
    }

    /** Forgets everything that arrived so far. */
    public void reset() {
        arrivals.clear();
        latencies.clear();
    }

    @Override
    public void close() {
        server.stop(0);
        threads.shutdownNow();
    }
}
