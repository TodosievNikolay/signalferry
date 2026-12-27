package io.github.todosievnikolay.signalferry.delivery;

import io.github.todosievnikolay.signalferry.config.SignalFerryProperties;
import io.github.todosievnikolay.signalferry.endpoint.AddressGuard;
import jakarta.annotation.PreDestroy;
import java.io.IOException;
import java.io.InputStream;
import java.net.SocketTimeoutException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.time.DateTimeException;
import java.time.Duration;
import java.time.Instant;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Arrays;
import java.util.Collection;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import org.apache.hc.client5.http.DnsResolver;
import org.apache.hc.client5.http.SystemDefaultDnsResolver;
import org.apache.hc.client5.http.classic.methods.HttpPost;
import org.apache.hc.client5.http.config.ConnectionConfig;
import org.apache.hc.client5.http.config.RequestConfig;
import org.apache.hc.client5.http.impl.classic.CloseableHttpClient;
import org.apache.hc.client5.http.impl.classic.HttpClients;
import org.apache.hc.client5.http.impl.io.PoolingHttpClientConnectionManagerBuilder;
import org.apache.hc.core5.http.ClassicHttpResponse;
import org.apache.hc.core5.http.ContentType;
import org.apache.hc.core5.http.Header;
import org.apache.hc.core5.http.HttpEntity;
import org.apache.hc.core5.http.HttpHeaders;
import org.apache.hc.core5.http.io.entity.ByteArrayEntity;
import org.apache.hc.core5.util.TimeValue;
import org.apache.hc.core5.util.Timeout;
import org.jspecify.annotations.Nullable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/**
 * Makes one HTTP request to a receiver that is not trusted: it may be slow, may answer with endless data or may try
 * to lead us to an internal address. Whatever happens, {@link #send} returns a result within the total timeout.
 */
@Component
class WebhookSender {

    private static final Logger log = LoggerFactory.getLogger(WebhookSender.class);

    private static final String USER_AGENT = "SignalFerry/0.1 (+https://github.com/TodosievNikolay)";
    /** A short answer is read to the end, so that the connection can be used again. */
    private static final int MAX_READ_BYTES = 16 * 1024;
    private static final int SNIPPET_CHARS = 1000;
    /** Shorter words are no secrets, for example the word Bearer. */
    private static final int MIN_SECRET_CHARS = 8;

    private final CloseableHttpClient client;
    private final Duration totalTimeout;
    private final ScheduledThreadPoolExecutor deadlines;

    @Autowired
    WebhookSender(SignalFerryProperties properties, AddressGuard guard) {
        this(properties, guard, SystemDefaultDnsResolver.INSTANCE);
    }

    WebhookSender(SignalFerryProperties properties, AddressGuard guard, DnsResolver dns) {
        this.totalTimeout = properties.http().totalTimeout();
        Timeout socketTimeout = Timeout.of(totalTimeout);
        this.client = HttpClients.custom()
                .setConnectionManager(PoolingHttpClientConnectionManagerBuilder.create()
                        .setDnsResolver(new GuardedDnsResolver(dns, guard))
                        .setMaxConnTotal(properties.dispatcher().maxInFlight())
                        .setMaxConnPerRoute(properties.dispatcher().maxInFlight())
                        .setDefaultConnectionConfig(ConnectionConfig.custom()
                                .setConnectTimeout(Timeout.of(properties.http().connectTimeout()))
                                .setSocketTimeout(socketTimeout)
                                // reconnecting now and then picks up DNS changes
                                .setTimeToLive(TimeValue.ofMinutes(5))
                                .build())
                        .build())
                .setDefaultRequestConfig(RequestConfig.custom()
                        .setConnectionRequestTimeout(socketTimeout)
                        .setResponseTimeout(socketTimeout)
                        .setProtocolUpgradeEnabled(false)
                        .build())
                .setUserAgent(USER_AGENT)
                .evictIdleConnections(TimeValue.ofSeconds(30))
                .setRetryStrategy(new StaleConnectionRetry())
                // a redirect could lead to an internal address
                .disableRedirectHandling()
                .disableCookieManagement()
                .disableAuthCaching()
                .disableContentCompression()
                .build();
        this.deadlines = new ScheduledThreadPoolExecutor(1, Thread.ofPlatform().daemon().name("webhook-deadlines").factory());
        this.deadlines.setRemoveOnCancelPolicy(true);
    }

    /**
     * @param chosen  the headers that somebody has chosen for this endpoint. Their values do not get into the result
     * @param headers ours, which count if a name is in both
     */
    AttemptResult send(String url, Map<String, String> chosen, Map<String, String> headers, byte[] body) {
        HttpPost request = new HttpPost(URI.create(url));
        chosen.forEach(request::setHeader);
        headers.forEach(request::setHeader);
        request.setEntity(new ByteArrayEntity(body, ContentType.APPLICATION_JSON));

        Instant startedAt = Instant.now();
        long start = System.nanoTime();
        // Socket timeouts restart with every byte, so a receiver that sends one byte per second would never hit them.
        AtomicBoolean deadlineReached = new AtomicBoolean();
        ScheduledFuture<?> deadline = deadlines.schedule(() -> {
            deadlineReached.set(true);
            request.cancel();
        }, totalTimeout.toMillis(), TimeUnit.MILLISECONDS);

        Response response = null;
        Outcome outcome;
        String error = null;
        try {
            response = execute(request, chosen.values());
            outcome = response.isSuccess() ? Outcome.DELIVERED : Outcome.REJECTED;
            error = response.isSuccess() ? null : "the receiver answered " + response.status();
        } catch (GuardedDnsResolver.AddressBlockedException e) {
            outcome = Outcome.ADDRESS_BLOCKED;
            error = e.getMessage();
        } catch (IOException e) {
            boolean timeout = deadlineReached.get() || e instanceof SocketTimeoutException;
            outcome = timeout ? Outcome.TIMEOUT : Outcome.CONNECTION_FAILED;
            error = timeout ? "no complete answer in time" : describe(e);
        } finally {
            deadline.cancel(false);
        }
        return new AttemptResult(outcome, response == null ? null : response.status(), error,
                response == null ? null : response.snippet(), response == null ? null : response.retryAfter(),
                startedAt, Duration.ofNanos(System.nanoTime() - start));
    }

    private record Response(int status, String snippet, @Nullable Duration retryAfter) {

        boolean isSuccess() {
            return status >= 200 && status < 300;
        }
    }

    private Response execute(HttpPost request, Collection<String> secrets) throws IOException {
        // executeOpen, because the variant with a handler would read the answer to its end, however long it is
        ClassicHttpResponse response = client.executeOpen(null, request, null);
        try {
            byte[] start = new byte[0];
            HttpEntity entity = response.getEntity();
            if (entity != null) {
                InputStream content = entity.getContent();
                start = content.readNBytes(MAX_READ_BYTES);
                if (start.length == MAX_READ_BYTES) {
                    // drop the connection, otherwise close() would try to read the rest
                    request.cancel();
                }
            }
            return new Response(response.getCode(), snippet(start, secrets), retryAfter(response));
        } finally {
            closeQuietly(response);
        }
    }

    /**
     * Closing a cancelled request throws. By then the answer is known, and an exception here would turn a delivered
     * webhook into a failed one and send it twice.
     */
    private static void closeQuietly(ClassicHttpResponse response) {
        try {
            response.close();
        } catch (IOException e) {
            log.debug("Closing a connection failed", e);
        }
    }

    private static String snippet(byte[] bytes, Collection<String> secrets) {
        // PostgreSQL cannot store the NUL character
        String text = hide(secrets, new String(bytes, StandardCharsets.UTF_8).replace("\0", ""));
        return text.length() <= SNIPPET_CHARS ? text : text.substring(0, SNIPPET_CHARS);
    }

    /** Servers for tests like to answer with the request, and everybody who may look at deliveries can read the answer. */
    private static String hide(Collection<String> secrets, String text) {
        List<String> words = secrets.stream().flatMap(secret -> Arrays.stream(secret.split(" ")))
                .filter(word -> word.length() >= MIN_SECRET_CHARS)
                // one of them can be a part of another
                .sorted(Comparator.comparingInt(String::length).reversed()).toList();
        for (String word : words) {
            // some JSON libraries write a slash like this
            text = text.replace(word, "…").replace(word.replace("/", "\\/"), "…");
        }
        return text;
    }

    /** The header holds a number of seconds or a date. */
    private static @Nullable Duration retryAfter(ClassicHttpResponse response) {
        Header header = response.getFirstHeader(HttpHeaders.RETRY_AFTER);
        if (header == null) {
            return null;
        }
        String value = header.getValue().strip();
        try {
            // nine digits are more than 30 years; anything longer is nonsense
            return value.matches("[0-9]{1,9}")
                    ? Duration.ofSeconds(Long.parseLong(value))
                    : Duration.between(Instant.now(), ZonedDateTime.parse(value, DateTimeFormatter.RFC_1123_DATE_TIME));
        } catch (DateTimeException e) {
            return null;
        }
    }

    private static String describe(IOException e) {
        String message = e.getMessage() == null ? e.getClass().getSimpleName() : e.getMessage();
        return snippet(message.getBytes(StandardCharsets.UTF_8), List.of());
    }

    @PreDestroy
    void close() throws IOException {
        deadlines.shutdownNow();
        client.close();
    }
}
