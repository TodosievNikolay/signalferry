package io.github.todosievnikolay.signalferry.client;

import java.io.IOException;
import java.lang.System.Logger;
import java.lang.System.Logger.Level;
import java.net.ConnectException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpRequest;
import java.net.http.HttpRequest.BodyPublishers;
import java.net.http.HttpResponse;
import java.net.http.HttpResponse.BodyHandlers;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

/** Sends requests, repeats them where that is safe, and moves on to the next node if one does not answer. */
final class Transport {

    private static final Logger log = System.getLogger(Transport.class.getPackageName());

    private static final int NOT_FOUND = 404;
    private static final int REQUEST_TIMEOUT = 408;
    private static final int TOO_MANY_REQUESTS = 429;
    private static final long FIRST_PAUSE_MS = 100;
    private static final long LONGEST_PAUSE_MS = 5_000;

    /**
     * @param body           null for none
     * @param idempotencyKey null for none
     * @param repeatable     true if doing it twice has the same effect as doing it once
     */
    record Request(String method, String path, String body, String idempotencyKey, boolean repeatable) {

        @Override
        public String toString() {
            return method + " " + path;
        }
    }

    private final HttpClient http;
    private final List<String> addresses;
    private final String apiKey;
    private final Duration timeout;
    private final Duration retryFor;
    /** The address that worked last. All calls share it, so a dead node costs time only once. */
    private final AtomicInteger current = new AtomicInteger();

    Transport(HttpClient http, List<String> addresses, String apiKey, Duration timeout, Duration retryFor) {
        this.http = http;
        this.addresses = addresses;
        this.apiKey = apiKey;
        this.timeout = timeout;
        this.retryFor = retryFor;
    }

    /** @return an answer with a status of 2xx, or 404 if an earlier attempt of the same call has already deleted it */
    HttpResponse<String> send(Request request) {
        long start = System.nanoTime();
        // true as soon as an attempt may have been carried out although we got no proper answer
        boolean unclear = false;
        for (int attempt = 1; ; attempt++) {
            int position = current.get();
            HttpResponse<String> response = null;
            Exception failure = null;
            try {
                response = exchange(request, addresses.get(position));
                int status = response.statusCode();
                if (status / 100 == 2 || status == NOT_FOUND && unclear && request.method().equals("DELETE")) {
                    return response;
                }
                if (status < 500 && status != TOO_MANY_REQUESTS && status != REQUEST_TIMEOUT) {
                    throw refused(request, response);
                }
            } catch (IOException | TimeoutException e) {
                failure = e;
            }

            boolean tooMany = response != null && response.statusCode() == TOO_MANY_REQUESTS;
            boolean notDone = tooMany || failure instanceof ConnectException || failure instanceof HttpConnectTimeoutException;
            unclear |= !notDone;
            // the limit of messages counts for all nodes together, so another one would say the same
            boolean askNextNode = !tooMany && attempt % addresses.size() != 0;
            if (!tooMany) {
                current.compareAndSet(position, (position + 1) % addresses.size());
            }
            Duration pause = askNextNode ? Duration.ZERO
                    : retryAfter(response).plus(backoff(attempt / addresses.size()));

            String problem = failure == null ? describe(response) : describe(failure);
            Duration spent = Duration.ofNanos(System.nanoTime() - start);
            if (!request.repeatable() && !notDone) {
                throw new UnavailableException(request + ": " + problem
                        + "; it is not repeated, because it may have been carried out", failure);
            }
            if (spent.plus(pause).compareTo(retryFor) > 0) {
                throw new UnavailableException(request + ": " + problem + "; gave up after " + attempt
                        + (attempt == 1 ? " attempt" : " attempts") + " in " + spent.toMillis() + " ms", failure);
            }
            log.log(Level.DEBUG, "{0}: {1}; next attempt in {2} ms", request, problem, pause.toMillis());
            sleep(pause, request);
        }
    }

    private HttpResponse<String> exchange(Request request, String address) throws IOException, TimeoutException {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create(address + request.path()))
                .header("Authorization", "Bearer " + apiKey)
                .header("Accept", "application/json")
                .header("User-Agent", "signalferry-java")
                .method(request.method(), request.body() == null ? BodyPublishers.noBody()
                        : BodyPublishers.ofString(request.body()));
        if (request.body() != null) {
            builder.header("Content-Type", "application/json");
        }
        if (request.idempotencyKey() != null) {
            builder.header("Idempotency-Key", request.idempotencyKey());
        }
        // The timeout of HttpRequest ends with the headers of the answer, and a body that never comes would block forever.
        CompletableFuture<HttpResponse<String>> answer =
                http.sendAsync(builder.build(), BodyHandlers.ofString(StandardCharsets.UTF_8));
        try {
            return answer.get(timeout.toNanos(), TimeUnit.NANOSECONDS);
        } catch (ExecutionException e) {
            if (e.getCause() instanceof IOException io) {
                throw io;
            }
            throw new IllegalStateException(e.getCause());
        } catch (TimeoutException e) {
            answer.cancel(true);
            throw e;
        } catch (InterruptedException e) {
            answer.cancel(true);
            throw interrupted(request, e);
        }
    }

    private static void sleep(Duration pause, Request request) {
        try {
            Thread.sleep(pause.toMillis());
        } catch (InterruptedException e) {
            throw interrupted(request, e);
        }
    }

    private static UnavailableException interrupted(Request request, InterruptedException e) {
        Thread.currentThread().interrupt();
        return new UnavailableException(request + ": the thread was interrupted", e);
    }

    /** Doubles from round to round. The random part keeps many clients from coming back at the same moment. */
    private static Duration backoff(int round) {
        long longest = Math.min(LONGEST_PAUSE_MS, FIRST_PAUSE_MS << Math.min(round, 10));
        return Duration.ofMillis(ThreadLocalRandom.current().nextLong(longest / 2, longest + 1));
    }

    private static Duration retryAfter(HttpResponse<?> response) {
        return response == null ? Duration.ZERO : response.headers().firstValue("Retry-After")
                .filter(value -> value.matches("[0-9]{1,9}"))
                .map(value -> Duration.ofSeconds(Long.parseLong(value))).orElse(Duration.ZERO);
    }

    private String describe(Exception failure) {
        if (failure instanceof TimeoutException) {
            return "no answer within " + timeout.toMillis() + " ms";
        }
        return failure instanceof ConnectException || failure instanceof HttpConnectTimeoutException
                ? "no connection" : "the connection broke (" + failure.getMessage() + ")";
    }

    private static String describe(HttpResponse<String> response) {
        String detail = problem(response).text("detail");
        return response.statusCode() + (detail == null ? "" : " " + detail);
    }

    private static RefusedException refused(Request request, HttpResponse<String> response) {
        Json.Fields problem = problem(response);
        Map<String, String> errors = new HashMap<>();
        if (problem.values().get("errors") instanceof Map<?, ?> fields) {
            fields.forEach((field, error) -> errors.put(String.valueOf(field), String.valueOf(error)));
        }
        return new RefusedException(request + ": " + describe(response) + (errors.isEmpty() ? "" : " " + errors),
                response.statusCode(), errors);
    }

    /** The body of an error; without any fields if it comes from something else, for example a proxy. */
    private static Json.Fields problem(HttpResponse<String> response) {
        try {
            Json.Fields problem = Json.Fields.of(response.body());
            problem.text("detail");
            return problem;
        } catch (Json.SyntaxException e) {
            return new Json.Fields(Map.of());
        }
    }
}
