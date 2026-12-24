package io.github.todosievnikolay.signalferry.demo;

import static io.github.todosievnikolay.signalferry.support.Browser.PASSWORD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import com.sun.net.httpserver.HttpServer;
import io.github.todosievnikolay.signalferry.account.AccountService;
import io.github.todosievnikolay.signalferry.account.Throttle;
import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.Browser;
import io.github.todosievnikolay.signalferry.support.Browser.Page;
import io.github.todosievnikolay.signalferry.support.ServerTest;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;
import java.util.stream.IntStream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.context.TestPropertySource;

/** The second repetition comes only after an hour, so the tests decide themselves when it is time for it. */
@ServerTest
@TestPropertySource(properties = {"signalferry.demo.enabled=true", "signalferry.retry.delays=100ms, 1h"})
class DemoIT {

    private static final Duration SOON = Duration.ofSeconds(8);
    private static final Proxy PROXY = new Proxy();
    /** The list of events. Their name would not do: it is also in the example for programmers. */
    private static final String JOURNEYS = "class=\"journeys\"";

    @LocalServerPort
    private int port;
    @Autowired
    private DemoService demo;
    @Autowired
    private Throttle throttle;
    @Autowired
    private AccountService accounts;
    @Autowired
    private JdbcClient jdbc;
    private Browser browser;

    @DynamicPropertySource
    static void publicAddress(DynamicPropertyRegistry registry) {
        registry.add("signalferry.dashboard.public-url", PROXY::url);
    }

    @AfterAll
    static void stopProxy() {
        PROXY.server.stop(0);
    }

    @BeforeEach
    void start() {
        PROXY.target = port;
        jdbc.sql("delete from throttle").update();
        jdbc.sql("delete from tenant where id = :id").param("id", DemoService.TENANT).update();
        browser = new Browser(port);
    }

    @Test
    void aVisitorSeesAnEventArriveWithTheRightSignature() {
        Page answer = browser.submit("/", "/demo/send");

        // the attempt can be on the page a moment before the new state of the delivery is
        Page page = awaitPage(browser, text -> text.contains("the signature is right") && !text.contains("data-live"));

        assertThat(answer.status()).isEqualTo(302);
        assertThat(answer.location()).isEqualTo("/");
        assertThat(page.text()).contains("Attempt 1: ", "HTTP 200", "webhook-id: ", "webhook-signature: v1,",
                "&quot;type&quot;:&quot;order.created&quot;");
        // the request has left the server and has come in again like one from outside
        assertThat(PROXY.requests).isEqualTo(1);
    }

    @Test
    void anEventWaitsUntilTheServerIsRepaired() {
        browser.submit("/", "/demo/switch", "down", "true");
        browser.submit("/", "/demo/send");
        Page broken = awaitPage(browser, text -> text.contains("Attempt 2: "));
        assertThat(broken.text()).contains("HTTP 503", "Retrying", "Repair it").doesNotContain("Deliver now", "HTTP 200");

        browser.submit("/", "/demo/switch", "down", "false");
        Page repaired = browser.get("/");
        assertThat(repaired.text()).contains("Take it down", "Deliver now", "data-live");
        browser.submit("/", "/demo/retry", "delivery", repaired.find("name=\"delivery\" value=\"([^\"]+)\""));

        Page arrived = awaitPage(browser, text -> text.contains("the signature is right"));
        assertThat(arrived.text()).contains("Attempt 3: ").doesNotContain("Deliver now");
    }

    @Test
    void visitorsAreStrangersToEachOther() {
        browser.submit("/", "/demo/switch", "down", "true");
        browser.submit("/", "/demo/send");
        awaitPage(browser, text -> text.contains("Attempt 2: "));
        UUID delivery = jdbc.sql("select id from delivery where tenant_id = :id").param("id", DemoService.TENANT)
                .query(UUID.class).single();
        Browser other = new Browser(port);

        assertThat(other.get("/").text()).contains("Take it down").doesNotContain("Attempt");
        assertThat(other.submit("/", "/demo/retry", "delivery", delivery.toString()).location()).isEqualTo("/");
        other.submit("/", "/demo/send");
        assertThat(other.submit("/", "/demo/retry", "delivery", delivery.toString()).location()).isEqualTo("/");

        assertThat(jdbc.sql("select attempt_count from delivery where id = :id").param("id", delivery)
                .query(Integer.class).single()).isEqualTo(2);
    }

    @Test
    void whoOnlyLooksLeavesNothingInTheDatabase() {
        Page page = browser.get("/");

        assertThat(page.text()).contains("Send an event", "Sign in").doesNotContain("data-live", "/signup");
        assertThat(browser.cookies()).containsOnlyKeys("SF_CSRF");
        assertThat(visits()).isZero();
    }

    @Test
    void membersFindTheWayToTheirDashboard() {
        String email = UUID.randomUUID() + "@example.com";
        accounts.signUp("Acme", email, PASSWORD);

        Page page = browser.signIn(email, PASSWORD).get("/");

        assertThat(page.text()).contains("href=\"/app\"").doesNotContain("href=\"/login\"");
    }

    @Test
    void aPageOfSomebodyElseCannotClickForAVisitor() {
        browser.submit("/", "/demo/switch", "down", "true");

        assertThat(browser.forge("/demo/send").location()).isEqualTo("/?cookies");
        assertThat(browser.get("/").text()).doesNotContain("Attempt 1: ", JOURNEYS);
        assertThat(browser.get("/?cookies").text()).contains("needs a cookie");
    }

    @Test
    void theReceiverRefusesWhatSignalFerryHasNotSigned() {
        browser.submit("/", "/demo/send");
        UUID consumer = jdbc.sql("select consumer_id from demo_visit").query(UUID.class).single();
        Api stranger = new Api(port, null);

        assertThat(stranger.post("/demo/receiver/" + consumer, "{}").status()).isEqualTo(401);
        assertThat(stranger.post("/demo/receiver/" + consumer, "{}", Map.of("webhook-id", "1", "webhook-timestamp",
                Long.toString(System.currentTimeMillis() / 1000), "webhook-signature", "v1,AAAA")).status()).isEqualTo(401);
        assertThat(stranger.post("/demo/receiver/" + UUID.randomUUID(), "{}").status()).isEqualTo(404);
    }

    @Test
    void tooManyClicksGetABreak() {
        IntStream.range(0, 60).forEach(i -> throttle.allowDemo("127.0.0.1"));

        assertThat(browser.submit("/", "/demo/send").location()).isEqualTo("/?busy");
        assertThat(browser.get("/?busy").text()).contains("takes a break");
        assertThat(visits()).isZero();
    }

    @Test
    void afterAnHourNothingIsLeft() {
        browser.submit("/", "/demo/send");
        awaitPage(browser, text -> text.contains("the signature is right"));
        Browser recent = new Browser(port);
        recent.submit("/", "/demo/send");
        jdbc.sql("update demo_visit set created_at = now() - interval '61 minutes' where consumer_id = (select min(id::text)::uuid from consumer where tenant_id = :id)")
                .param("id", DemoService.TENANT).update();

        assertThat(browser.get("/").text()).doesNotContain("Attempt 1: ", JOURNEYS);
        demo.cleanUp();

        assertThat(jdbc.sql("select count(*) from message where tenant_id = :id").param("id", DemoService.TENANT)
                .query(Integer.class).single()).isEqualTo(1);
        assertThat(recent.get("/").text()).contains(JOURNEYS);
        // and the first visitor can begin again
        browser.submit("/", "/demo/send");
        assertThat(browser.get("/").text()).contains(JOURNEYS);
    }

    private int visits() {
        return jdbc.sql("select count(*) from demo_visit").query(Integer.class).single();
    }

    private static Page awaitPage(Browser browser, Predicate<String> condition) {
        return await().atMost(SOON).until(() -> browser.get("/"), page -> condition.test(page.text()));
    }

    /** Stands in front of the server like Caddy, at the address that everybody knows. */
    private static final class Proxy {

        private final HttpServer server;
        private volatile int target;
        private volatile int requests;

        Proxy() {
            try {
                server = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            } catch (IOException e) {
                throw new IllegalStateException(e);
            }
            HttpClient client = HttpClient.newHttpClient();
            server.createContext("/", exchange -> {
                try (exchange) {
                    requests++;
                    HttpRequest.Builder request = HttpRequest.newBuilder(
                                    URI.create("http://localhost:" + target + exchange.getRequestURI()))
                            .POST(HttpRequest.BodyPublishers.ofByteArray(exchange.getRequestBody().readAllBytes()));
                    exchange.getRequestHeaders().forEach((name, values) -> {
                        if (name.toLowerCase().startsWith("webhook-") || name.equalsIgnoreCase("content-type")) {
                            request.header(name, values.getFirst());
                        }
                    });
                    HttpResponse<byte[]> answer = client.send(request.build(), HttpResponse.BodyHandlers.ofByteArray());
                    exchange.sendResponseHeaders(answer.statusCode(), answer.body().length);
                    exchange.getResponseBody().write(answer.body());
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            });
            server.start();
        }

        String url() {
            return "http://localhost:" + server.getAddress().getPort();
        }
    }
}
