package io.github.todosievnikolay.signalferry.delivery;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sun.net.httpserver.Headers;
import io.github.todosievnikolay.signalferry.endpoint.AddressGuard;
import io.github.todosievnikolay.signalferry.support.Receiver;
import io.github.todosievnikolay.signalferry.support.TestProperties;
import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.UnknownHostException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.IntUnaryOperator;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;

/** The total timeout is 700 ms here, see TestProperties. */
class WebhookSenderTest {

    private static final byte[] BODY = "{\"a\":1}".getBytes(StandardCharsets.UTF_8);

    private final Receiver receiver = new Receiver();
    private WebhookSender sender = sender(true, SystemDefaultDnsResolver.INSTANCE);

    @AfterEach
    void close() throws IOException {
        sender.close();
        receiver.close();
    }

    @Test
    void sendsBodyAndHeadersAndReportsSuccess() {
        receiver.behave((exchange, number) -> {
            exchange.sendResponseHeaders(200, 2);
            exchange.getResponseBody().write("ok".getBytes());
        });

        AttemptResult result = sender.send(receiver.url(), Map.of(), Map.of("webhook-id", "m1"), BODY);

        assertThat(result.outcome()).isEqualTo(Outcome.DELIVERED);
        assertThat(result.statusCode()).isEqualTo(200);
        assertThat(result.responseSnippet()).isEqualTo("ok");
        assertThat(receiver.requests()).singleElement().satisfies(request -> {
            assertThat(request.id()).isEqualTo("m1");
            assertThat(request.body()).isEqualTo(BODY);
        });
    }

    @Test
    void chosenHeadersComeAlongButOursCount() {
        List<Headers> received = new CopyOnWriteArrayList<>();
        receiver.behave((exchange, number) -> {
            received.add(exchange.getRequestHeaders());
            exchange.sendResponseHeaders(200, -1);
        });

        sender.send(receiver.url(), Map.of("X-Key", "k", "Webhook-Id", "forged"), Map.of("webhook-id", "m1"), BODY);

        assertThat(received).singleElement().satisfies(headers -> {
            assertThat(headers.get("X-Key")).containsExactly("k");
            assertThat(headers.get("webhook-id")).containsExactly("m1");
        });
    }

    @Test
    void anAnswerThatRepeatsTheHeadersIsKeptWithoutThem() {
        String longKey = "k/".repeat(900);
        Map<String, String> chosen = Map.of("Authorization", "Bearer " + longKey, "X-Part", "k/".repeat(5), "X-Shop", "42");
        receiver.behave((exchange, number) -> {
            // the limit for the log is in the middle of the key
            byte[] answer = ("Bearer 42 " + "k/".repeat(5) + " " + longKey.replace("/", "\\/") + "!").getBytes();
            exchange.sendResponseHeaders(400, answer.length);
            exchange.getResponseBody().write(answer);
        });

        AttemptResult result = sender.send(receiver.url(), chosen, Map.of(), BODY);

        assertThat(result.responseSnippet()).as("short words are no secrets").isEqualTo("Bearer 42 … …!");
    }

    @ParameterizedTest
    @ValueSource(ints = {400, 404, 410, 500, 503})
    void everyOtherStatusIsAFailureAndIsNotRetriedHere(int status) {
        receiver.behave(Receiver.status(status));

        AttemptResult result = sender.send(receiver.url(), Map.of(), Map.of(), BODY);

        assertThat(result.outcome()).isEqualTo(Outcome.REJECTED);
        assertThat(result.statusCode()).isEqualTo(status);
        assertThat(result.gone()).isEqualTo(status == 410);
        assertThat(receiver.requests()).hasSize(1);
    }

    @ParameterizedTest
    @ValueSource(ints = {301, 302, 307, 308})
    void redirectsAreNotFollowed(int status) {
        receiver.behave((exchange, number) -> {
            exchange.getResponseHeaders().set("Location", receiver.url() + "/elsewhere");
            exchange.sendResponseHeaders(status, -1);
        });

        assertThat(sender.send(receiver.url(), Map.of(), Map.of(), BODY).outcome()).isEqualTo(Outcome.REJECTED);
        assertThat(receiver.requests()).hasSize(1);
    }

    @Test
    void aSilentReceiverHitsTheTimeout() {
        receiver.behave((exchange, number) -> Thread.sleep(3000));

        assertTimeout(sender.send(receiver.url(), Map.of(), Map.of(), BODY));
    }

    @Test
    void aReceiverThatDripsBytesHitsTheTimeoutToo() {
        receiver.behave((exchange, number) -> {
            exchange.sendResponseHeaders(200, 0);
            for (int i = 0; i < 40; i++) {
                exchange.getResponseBody().write('x');
                exchange.getResponseBody().flush();
                Thread.sleep(100);
            }
        });

        assertTimeout(sender.send(receiver.url(), Map.of(), Map.of(), BODY));
    }

    @Test
    void anEndlessAnswerIsCutOff() {
        receiver.behave((exchange, number) -> {
            exchange.sendResponseHeaders(200, 0);
            byte[] block = "y".repeat(8192).getBytes();
            while (true) {
                exchange.getResponseBody().write(block);
            }
        });

        AttemptResult result = sender.send(receiver.url(), Map.of(), Map.of(), BODY);

        assertThat(result.outcome()).isEqualTo(Outcome.DELIVERED);
        assertThat(result.responseSnippet()).hasSize(1000);
        assertThat(result.duration()).isLessThan(Duration.ofMillis(700));
    }

    @Test
    void nulCharactersAreRemovedFromTheAnswer() {
        receiver.behave((exchange, number) -> {
            exchange.sendResponseHeaders(500, 3);
            exchange.getResponseBody().write(new byte[] {'a', 0, 'b'});
        });

        assertThat(sender.send(receiver.url(), Map.of(), Map.of(), BODY).responseSnippet()).isEqualTo("ab");
    }

    @Test
    void aClosedPortIsAConnectionFailure() throws IOException {
        int port;
        try (ServerSocket socket = new ServerSocket(0)) {
            port = socket.getLocalPort();
        }

        AttemptResult result = sender.send("http://127.0.0.1:" + port, Map.of(), Map.of(), BODY);

        assertThat(result.outcome()).isIn(Outcome.CONNECTION_FAILED, Outcome.TIMEOUT);
        assertThat(result.statusCode()).isNull();
    }

    @Test
    void aKeptAliveConnectionThatTheReceiverClosesIsReplacedAtOnce() throws Exception {
        // the first connection answers one request and breaks during the second one
        try (RawReceiver raw = new RawReceiver(connection -> connection == 1 ? 1 : 100)) {
            assertThat(sender.send(raw.url(), Map.of(), Map.of(), BODY).outcome()).isEqualTo(Outcome.DELIVERED);

            assertThat(sender.send(raw.url(), Map.of(), Map.of(), BODY).outcome()).isEqualTo(Outcome.DELIVERED);

            assertThat(raw.connections.get()).isEqualTo(2);
            assertThat(raw.requests.get()).isEqualTo(3);
        }
    }

    @Test
    void aRestartOfTheReceiverIsNotNoticedEvenWithManyOpenConnections() throws Exception {
        int open = TestProperties.create(true, true, TestProperties.MASTER_KEY).dispatcher().maxInFlight();
        CountDownLatch allConnected = new CountDownLatch(open);
        try (ExecutorService senders = Executors.newFixedThreadPool(open);
                RawReceiver raw = new RawReceiver(connection -> {
                    allConnected.countDown();
                    if (connection <= open) {
                        awaitQuietly(allConnected);
                    }
                    return connection <= open ? 1 : 100;
                })) {
            List<Callable<AttemptResult>> calls = Collections.nCopies(open, () -> sender.send(raw.url(), Map.of(), Map.of(), BODY));
            assertThat(senders.invokeAll(calls)).extracting(call -> call.get().outcome()).containsOnly(Outcome.DELIVERED);

            // now every connection in the pool is dead
            assertThat(sender.send(raw.url(), Map.of(), Map.of(), BODY).outcome()).isEqualTo(Outcome.DELIVERED);
            assertThat(raw.connections.get()).isEqualTo(open + 1);
        }
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(5, TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Test
    void aNewConnectionThatBreaksIsARealFailure() throws Exception {
        try (RawReceiver raw = new RawReceiver(connection -> 0)) {
            assertThat(sender.send(raw.url(), Map.of(), Map.of(), BODY).outcome()).isEqualTo(Outcome.CONNECTION_FAILED);

            assertThat(raw.requests.get()).isEqualTo(1);
        }
    }

    /** Speaks HTTP over a plain socket, because a normal server does not break connections on demand. */
    private static final class RawReceiver implements AutoCloseable {

        private final ServerSocket server = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
        private final AtomicInteger connections = new AtomicInteger();
        private final AtomicInteger requests = new AtomicInteger();

        /** @param answersOf how many requests the connection with this number answers before it breaks */
        RawReceiver(IntUnaryOperator answersOf) throws IOException {
            Thread.ofPlatform().daemon().start(() -> {
                try {
                    while (true) {
                        Socket socket = server.accept();
                        Thread.ofPlatform().daemon().start(() -> serve(socket, answersOf));
                    }
                } catch (IOException e) {
                    // the test is over
                }
            });
        }

        private void serve(Socket socket, IntUnaryOperator answersOf) {
            try (socket) {
                int answers = answersOf.applyAsInt(connections.incrementAndGet());
                while (readRequest(socket.getInputStream())) {
                    requests.incrementAndGet();
                    if (answers-- == 0) {
                        break;
                    }
                    socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".getBytes());
                }
            } catch (IOException e) {
                // the sender has closed the connection
            }
        }

        private static boolean readRequest(InputStream in) throws IOException {
            StringBuilder text = new StringBuilder();
            while (!text.toString().endsWith(new String(BODY))) {
                int next = in.read();
                if (next < 0) {
                    return false;
                }
                text.append((char) next);
            }
            return true;
        }

        String url() {
            return "http://127.0.0.1:" + server.getLocalPort() + "/hook";
        }

        @Override
        public void close() throws IOException {
            server.close();
        }
    }

    @ParameterizedTest
    @ValueSource(strings = {"7", "Wed, 21 Oct 2099 07:28:00 GMT"})
    void readsBothFormsOfRetryAfter(String value) {
        receiver.behave((exchange, number) -> {
            exchange.getResponseHeaders().set("Retry-After", value);
            exchange.sendResponseHeaders(503, -1);
        });

        assertThat(sender.send(receiver.url(), Map.of(), Map.of(), BODY).retryAfter()).isGreaterThan(Duration.ofSeconds(6));
    }

    @Test
    void ignoresARetryAfterThatMakesNoSense() {
        receiver.behave((exchange, number) -> {
            exchange.getResponseHeaders().set("Retry-After", "soon");
            exchange.sendResponseHeaders(503, -1);
        });

        assertThat(sender.send(receiver.url(), Map.of(), Map.of(), BODY).retryAfter()).isNull();
    }

    /** The last two are other spellings of 127.0.0.1 that a check of the URL text would miss. */
    @ParameterizedTest
    @ValueSource(strings = {"127.0.0.1", "localhost", "[::1]", "[::ffff:127.0.0.1]", "2130706433"})
    void internalAddressesAreBlockedHoweverTheyAreWritten(String host) throws IOException {
        sender.close();
        sender = sender(false, SystemDefaultDnsResolver.INSTANCE);

        AttemptResult result = sender.send("http://" + host + ":" + receiver.port() + "/hook", Map.of(), Map.of(), BODY);

        assertThat(result.outcome()).isEqualTo(Outcome.ADDRESS_BLOCKED);
        assertThat(receiver.requests()).isEmpty();
    }

    @Test
    void aNameThatResolvesToAnInternalAddressIsBlockedWithoutNamingTheAddress() throws IOException {
        sender.close();
        sender = sender(false, resolver(host -> "127.0.0.1"));

        AttemptResult result = sender.send("http://innocent.example:" + receiver.port() + "/hook", Map.of(), Map.of(), BODY);

        assertThat(result.outcome()).isEqualTo(Outcome.ADDRESS_BLOCKED);
        assertThat(result.error()).doesNotContain("127.0.0.1");
        assertThat(receiver.requests()).isEmpty();
    }

    @Test
    void theAddressIsCheckedAgainForEveryConnection() throws IOException {
        AtomicInteger lookups = new AtomicInteger();
        // DNS rebinding: a public address first, an internal one afterwards
        GuardedDnsResolver dns = new GuardedDnsResolver(
                resolver(host -> lookups.incrementAndGet() == 1 ? "1.1.1.1" : "127.0.0.1"), new AddressGuard(false));

        assertThat(dns.resolve("rebind.example")).containsExactly(InetAddress.ofLiteral("1.1.1.1"));
        assertThatThrownBy(() -> dns.resolve("rebind.example"))
                .isInstanceOf(GuardedDnsResolver.AddressBlockedException.class);
    }

    private static void assertTimeout(AttemptResult result) {
        assertThat(result.outcome()).isEqualTo(Outcome.TIMEOUT);
        assertThat(result.duration()).isBetween(Duration.ofMillis(600), Duration.ofMillis(1500));
    }

    private static WebhookSender sender(boolean allowPrivateNetworks, DnsResolver dns) {
        return new WebhookSender(TestProperties.create(true, allowPrivateNetworks, TestProperties.MASTER_KEY),
                new AddressGuard(allowPrivateNetworks), dns);
    }

    private static DnsResolver resolver(java.util.function.UnaryOperator<String> addressOf) {
        return new DnsResolver() {
            @Override
            public InetAddress[] resolve(String host) {
                return new InetAddress[] {InetAddress.ofLiteral(addressOf.apply(host))};
            }

            @Override
            public String resolveCanonicalHostname(String host) throws UnknownHostException {
                return host;
            }
        };
    }
}
