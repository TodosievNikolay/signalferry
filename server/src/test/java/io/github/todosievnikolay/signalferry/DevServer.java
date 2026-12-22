package io.github.todosievnikolay.signalferry;

import com.sun.net.httpserver.HttpServer;
import io.github.todosievnikolay.signalferry.support.TestDatabase;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import org.springframework.boot.SpringApplication;
import org.springframework.context.ConfigurableApplicationContext;

/**
 * Starts everything for development with one command and without Docker: a throwaway PostgreSQL, the server on port
 * 8086 and a demo receiver on port 8087 that prints every webhook. A demo account has a week of
 * invented history to look at. All data is gone after a restart.
 */
public final class DevServer {

    private static final int RECEIVER_PORT = 8087;

    private DevServer() {
    }

    public static void main(String[] args) throws IOException {
        startDemoReceiver();
        SpringApplication application = new SpringApplication(SignalFerryApplication.class);
        application.setAdditionalProfiles("dev");
        application.addInitializers(new TestDatabase());
        ConfigurableApplicationContext context = application.run(args);
        DemoData.create(context, RECEIVER_PORT);
        System.out.println("""

                Dashboard               http://localhost:8086 with %s and %s
                API and documentation   http://localhost:8086/docs
                Admin token             dev-admin-token-not-a-secret
                Demo receiver           http://localhost:%d/ok (always 200), /fail (always 500), /flaky (every second)
                """.formatted(DemoData.EMAIL, DemoData.PASSWORD, RECEIVER_PORT));
    }

    private static void startDemoReceiver() throws IOException {
        HttpServer receiver = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), RECEIVER_PORT), 0);
        int[] calls = {0};
        receiver.createContext("/", exchange -> {
            try (exchange) {
                String path = exchange.getRequestURI().getPath();
                boolean fail = path.equals("/fail") || (path.equals("/flaky") && ++calls[0] % 2 == 1);
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                System.out.printf("RECEIVER %s attempt %s -> %d  %s%n", path,
                        exchange.getRequestHeaders().getFirst("signalferry-attempt"), fail ? 500 : 200, body);
                byte[] answer = (fail ? "{\"error\":\"the order database is down\"}" : "{\"received\":true}")
                        .getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(fail ? 500 : 200, answer.length);
                exchange.getResponseBody().write(answer);
            }
        });
        receiver.start();
    }
}
