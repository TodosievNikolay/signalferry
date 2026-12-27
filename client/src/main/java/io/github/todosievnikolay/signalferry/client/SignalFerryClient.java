package io.github.todosievnikolay.signalferry.client;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.function.Function;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Sends webhooks through SignalFerry.
 *
 * <pre>{@code
 * SignalFerryClient ferry = SignalFerryClient.create("https://hooks.example.com", apiKey);
 * ferry.send("shop-42", Message.of("order.created", json).withKey("order-17-created"));
 * }</pre>
 *
 * <p>Create one client and share it between all threads. Every method waits for the answer. It throws
 * {@link RefusedException} if the server says no, and {@link UnavailableException} if there is no answer. Before that a
 * call is repeated for up to 30 seconds, but only if this cannot do anything twice.
 *
 * <p>Methods that return a {@link Stream} load page after page while the stream is read, newest first.
 */
public final class SignalFerryClient {

    private static final Pattern CONSUMER = Pattern.compile("[A-Za-z0-9][A-Za-z0-9._-]{0,99}");
    private static final Pattern EVENT_TYPE = Pattern.compile("[A-Za-z0-9_-]+(\\.[A-Za-z0-9_-]+)*");
    private static final int PAGE_SIZE = 100;

    private final Transport transport;

    private SignalFerryClient(Transport transport) {
        this.transport = transport;
    }

    /** @param address for example {@code https://hooks.example.com} */
    public static SignalFerryClient create(String address, String apiKey) {
        return builder(apiKey, address).build();
    }

    /**
     * @param addresses one, or several nodes of the same installation: if one does not answer, the client goes to the
     *                  next one
     */
    public static Builder builder(String apiKey, String... addresses) {
        return new Builder(apiKey, List.of(addresses));
    }

    public static final class Builder {

        private final String apiKey;
        private final List<String> addresses;
        private Duration timeout = Duration.ofSeconds(10);
        private Duration retryFor = Duration.ofSeconds(30);
        private HttpClient http;

        private Builder(String apiKey, List<String> addresses) {
            // a key from a file often has a line break at the end
            this.apiKey = apiKey.strip();
            if (!this.apiKey.matches("[\\x21-\\x7E]+")) {
                throw new IllegalArgumentException("this is not an API key");
            }
            if (addresses.isEmpty()) {
                throw new IllegalArgumentException("an address is missing");
            }
            this.addresses = addresses.stream().map(Builder::check).toList();
        }

        private static String check(String address) {
            URI uri = URI.create(address);
            if (uri.getHost() == null || uri.getQuery() != null || uri.getFragment() != null
                    || !("https".equals(uri.getScheme()) || "http".equals(uri.getScheme()))) {
                throw new IllegalArgumentException("an address looks like https://hooks.example.com, not " + address);
            }
            return address.replaceAll("/+$", "");
        }

        /** How long to wait for the answer to one attempt; 10 seconds by default. */
        public Builder timeout(Duration timeout) {
            if (timeout.isNegative() || timeout.isZero()) {
                throw new IllegalArgumentException("the timeout must be longer than nothing");
            }
            this.timeout = timeout;
            return this;
        }

        /**
         * For how long a failed call is repeated; 30 seconds by default. No attempt starts later than that. With
         * {@link Duration#ZERO} there is only one.
         */
        public Builder retryFor(Duration retryFor) {
            this.retryFor = Objects.requireNonNull(retryFor);
            return this;
        }

        /** Replaces the HTTP client, for example to use a proxy or your own certificates. */
        public Builder httpClient(HttpClient http) {
            this.http = Objects.requireNonNull(http);
            return this;
        }

        public SignalFerryClient build() {
            HttpClient client = http != null ? http : HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                    .connectTimeout(Duration.ofSeconds(3)).build();
            return new SignalFerryClient(new Transport(client, addresses, apiKey, timeout, retryFor));
        }
    }

    /**
     * Hands over a message. When this method returns, the message is stored and will be delivered, even if the server
     * crashes a moment later.
     *
     * @param consumer the key of the customer who gets the message
     */
    public Accepted send(String consumer, Message message) {
        Json.Writer body = Json.writer().with("eventType", message.eventType()).raw("payload", message.payload());
        if (message.orderingKey() != null) {
            body = body.with("orderingKey", message.orderingKey());
        }
        HttpResponse<String> response = transport.send(new Transport.Request("POST",
                consumerPath(consumer) + "/messages", body.toString(), message.idempotencyKey(), true));
        boolean replayed = response.headers().firstValue("Idempotent-Replayed").map("true"::equals).orElse(false);
        return read(response, fields -> new Accepted(fields.id("id"), fields.number("deliveries"), replayed));
    }

    /** Creates a consumer, or changes the name if there is one with this key. */
    public Consumer putConsumer(String key, String name) {
        return call("PUT", consumerPath(key), Json.writer().with("name", name).toString(), true, Consumer::read);
    }

    public Consumer consumer(String key) {
        return get(consumerPath(key), Consumer::read);
    }

    public Stream<Consumer> consumers() {
        return pages("/v1/consumers", "", Consumer::read);
    }

    /** Deletes a consumer with all endpoints, messages and deliveries. */
    public void deleteConsumer(String key) {
        delete(consumerPath(key));
    }

    /** A link that works for 10 minutes, see {@link #createPortalLink(String, String, Duration)}. */
    public PortalLink createPortalLink(String consumer, String returnUrl) {
        return createPortalLink(consumer, returnUrl, Duration.ofMinutes(10));
    }

    /**
     * Lets a customer into the portal. Check first that the person who asks for it may do this for the customer. Then
     * create a link and redirect to it.
     *
     * @param returnUrl where your customer goes afterwards, or null
     * @param validFor  at least one minute and at most seven days
     */
    public PortalLink createPortalLink(String consumer, String returnUrl, Duration validFor) {
        Json.Writer body = Json.writer().with("validMinutes", (int) validFor.toMinutes());
        if (returnUrl != null) {
            body = body.with("returnUrl", returnUrl);
        }
        // a second link does no harm: nobody ever gets to know the first one
        return call("POST", consumerPath(consumer) + "/portal-links", body.toString(), true,
                fields -> new PortalLink(fields.text("url"), fields.time("expiresAt")));
    }

    /** Ends all links of a customer and signs everybody out who came in through one, for example after an account was stolen. */
    public void endPortalAccess(String consumer) {
        delete(consumerPath(consumer) + "/portal-links");
    }

    /**
     * Describes an event for your customers, who see the list in the portal and choose from it. Your application can do
     * this every time it starts. It has no influence on what is delivered: events without a description arrive as well.
     *
     * @param name        for example {@code order.created}
     * @param description when it happens, or an empty text
     * @param example     an invented payload as JSON text, which every customer can see; or null
     */
    public EventType putEventType(String name, String description, String example) {
        Json.Writer body = Json.writer().with("description", description);
        if (example != null) {
            body = body.raw("example", Json.check(example, "the example"));
        }
        return call("PUT", eventTypePath(name), body.toString(), true, EventType::read);
    }

    /** Sorted by name. */
    public Stream<EventType> eventTypes() {
        return pages("/v1/event-types", "", EventType::read);
    }

    /** Removes only the description: endpoints that have chosen this event still get it. */
    public void deleteEventType(String name) {
        delete(eventTypePath(name));
    }

    /**
     * @param eventTypes which events to send to this URL, for example {@code order.created} or {@code invoice.*};
     *                   empty means all of them
     */
    public Endpoint.Created createEndpoint(String consumer, String url, String description, List<String> eventTypes) {
        return createEndpoint(consumer, url, description, eventTypes, null);
    }

    /** @param template what the receiver gets instead of the usual event, see {@link Endpoint.Changes#template}; or null */
    public Endpoint.Created createEndpoint(String consumer, String url, String description, List<String> eventTypes,
            String template) {
        Endpoint.Changes endpoint = Endpoint.at(url).description(description).eventTypes(eventTypes);
        return createEndpoint(consumer, template == null ? endpoint : endpoint.template(template));
    }

    /** @param endpoint begins with {@link Endpoint#at}; what is not mentioned is empty at first */
    public Endpoint.Created createEndpoint(String consumer, Endpoint.Changes endpoint) {
        return call("POST", consumerPath(consumer) + "/endpoints", endpoint.json(), false, fields ->
                new Endpoint.Created(Endpoint.read(fields.object("endpoint")), fields.text("secret")));
    }

    public Endpoint endpoint(String consumer, UUID id) {
        return get(endpointPath(consumer, id), Endpoint::read);
    }

    public Stream<Endpoint> endpoints(String consumer) {
        return pages(consumerPath(consumer) + "/endpoints", "", Endpoint::read);
    }

    /** @param changes see {@link Endpoint#change()}, {@link Endpoint#pause()} and {@link Endpoint#activate()} */
    public Endpoint updateEndpoint(String consumer, UUID id, Endpoint.Changes changes) {
        return call("PATCH", endpointPath(consumer, id), changes.json(), true, Endpoint::read);
    }

    public void deleteEndpoint(String consumer, UUID id) {
        delete(endpointPath(consumer, id));
    }

    /**
     * Creates a new signing secret.
     *
     * @param overlapHours for how long requests are signed with the old secret too, 0 to 168
     * @return the new secret, which is shown only once
     */
    public String rotateSecret(String consumer, UUID id, int overlapHours) {
        return call("POST", endpointPath(consumer, id) + "/rotate-secret",
                Json.writer().with("overlapHours", overlapHours).toString(), false, fields -> fields.text("secret"));
    }

    /**
     * Sends a short event of the type {@code signalferry.test} to this endpoint only.
     *
     * @return the id of the delivery, see {@link #delivery(UUID)}
     */
    public UUID sendTest(String consumer, UUID id) {
        return call("POST", endpointPath(consumer, id) + "/test", null, false, fields -> fields.id("deliveryId"));
    }

    /**
     * Sends the example of an event to this endpoint only, see {@link #putEventType}. It arrives like a real event, with
     * {@code "test": true} in the body.
     *
     * @return the id of the delivery, see {@link #delivery(UUID)}
     */
    public UUID sendTest(String consumer, UUID id, String eventType) {
        return call("POST", endpointPath(consumer, id) + "/test", Json.writer().with("eventType", eventType).toString(), false,
                fields -> fields.id("deliveryId"));
    }

    public Stream<Delivery> deliveries(Delivery.Filter filter) {
        String conditions = parameter("messageId", filter.messageId()) + parameter("endpointId", filter.endpointId())
                + parameter("status", filter.status());
        return pages("/v1/deliveries", conditions, Delivery::read);
    }

    public Delivery.Details delivery(UUID id) {
        return get("/v1/deliveries/" + id, fields -> new Delivery.Details(Delivery.read(fields.object("delivery")),
                fields.objects("attempts").stream().map(Delivery::readAttempt).toList()));
    }

    /** Sends a delivery again, also one that has succeeded. The receiver gets the same {@code webhook-id}. */
    public Delivery retryDelivery(UUID id) {
        return call("POST", "/v1/deliveries/" + id + "/retry", null, false, Delivery::read);
    }

    /**
     * Gives a delivery up that has not succeeded yet, so the next message with the same ordering key can be sent.
     *
     * @see Message#withOrderingKey
     */
    public Delivery skipDelivery(UUID id) {
        return call("POST", "/v1/deliveries/" + id + "/skip", null, false, Delivery::read);
    }

    /**
     * Sends everything again that has failed for good, for example after an outage of the receiver.
     *
     * @param since only messages that were created at that time or later
     * @return the number of deliveries
     */
    public int replayFailed(String consumer, UUID endpointId, Instant since) {
        return call("POST", endpointPath(consumer, endpointId) + "/replay-failed",
                Json.writer().with("since", since.toString()).toString(), false, fields -> fields.number("replayed"));
    }

    private <T> T get(String path, Function<Json.Fields, T> reader) {
        return call("GET", path, null, true, reader);
    }

    private void delete(String path) {
        transport.send(new Transport.Request("DELETE", path, null, null, true));
    }

    private <T> T call(String method, String path, String body, boolean repeatable, Function<Json.Fields, T> reader) {
        return read(transport.send(new Transport.Request(method, path, body, null, repeatable)), reader);
    }

    private static <T> T read(HttpResponse<String> response, Function<Json.Fields, T> reader) {
        try {
            return reader.apply(Json.Fields.of(response.body()));
        } catch (RuntimeException e) {
            throw new UnavailableException(response.uri() + " does not answer like SignalFerry; is the address right?", e);
        }
    }

    private record Page<T>(List<T> data, UUID nextCursor) {
    }

    private <T> Stream<T> pages(String path, String conditions, Function<Json.Fields, T> reader) {
        Function<UUID, Page<T>> load = cursor -> get(
                path + "?limit=" + PAGE_SIZE + conditions + parameter("cursor", cursor),
                fields -> new Page<>(fields.objects("data").stream().map(reader).toList(), fields.id("nextCursor")));
        return Stream.iterate(load.apply(null), Objects::nonNull,
                page -> page.nextCursor() == null ? null : load.apply(page.nextCursor()))
                .flatMap(page -> page.data().stream());
    }

    private static String parameter(String name, Object value) {
        return value == null ? "" : "&" + name + "=" + value;
    }

    /** Checked here because it becomes a part of the URL, where {@code ..} or a slash would lead somewhere else. */
    private static String consumerPath(String key) {
        if (!CONSUMER.matcher(key).matches()) {
            throw new IllegalArgumentException("a consumer key has 1 to 100 letters, digits, dots, dashes or underscores "
                    + "and starts with a letter or a digit");
        }
        return "/v1/consumers/" + key;
    }

    private static String eventTypePath(String name) {
        if (!EVENT_TYPE.matcher(name).matches()) {
            throw new IllegalArgumentException("an event type looks like order.created");
        }
        return "/v1/event-types/" + name;
    }

    private static String endpointPath(String consumer, UUID id) {
        return consumerPath(consumer) + "/endpoints/" + Objects.requireNonNull(id);
    }
}
