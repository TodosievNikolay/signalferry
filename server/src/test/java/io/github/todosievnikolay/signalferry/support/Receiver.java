package io.github.todosievnikolay.signalferry.support;

import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** A customer's server whose behaviour the test controls. */
public final class Receiver implements AutoCloseable {

    public record Request(String id, String timestamp, String signature, String attempt, byte[] body) {
    }

    @FunctionalInterface
    public interface Behaviour {

        void answer(HttpExchange exchange, int requestNumber) throws Exception;
    }

    private final HttpServer server;
    private final ExecutorService threads = Executors.newCachedThreadPool();
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private volatile Behaviour behaviour = status(200);

    public Receiver() {
        try {
            server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
        server.setExecutor(threads);
        server.createContext("/", exchange -> {
            try (exchange) {
                byte[] body = exchange.getRequestBody().readAllBytes();
                int number;
                synchronized (requests) {
                    requests.add(new Request(header(exchange, "webhook-id"), header(exchange, "webhook-timestamp"),
                            header(exchange, "webhook-signature"), header(exchange, "signalferry-attempt"), body));
                    number = requests.size();
                }
                behaviour.answer(exchange, number);
            } catch (Exception e) {
                // the sender hung up, which some tests provoke on purpose
            }
        });
        server.start();
    }

    public static Behaviour status(int status) {
        return (exchange, number) -> exchange.sendResponseHeaders(status, -1);
    }

    public Receiver behave(Behaviour behaviour) {
        this.behaviour = behaviour;
        return this;
    }

    public String url() {
        return "http://127.0.0.1:" + port() + "/hook";
    }

    public int port() {
        return server.getAddress().getPort();
    }

    public List<Request> requests() {
        return requests;
    }

    private static String header(HttpExchange exchange, String name) {
        return exchange.getRequestHeaders().getFirst(name);
    }

    @Override
    public void close() {
        server.stop(0);
        threads.shutdownNow();
    }
}
