package io.github.todosievnikolay.signalferry.message;

import io.github.todosievnikolay.signalferry.condition.Conditions;
import io.github.todosievnikolay.signalferry.config.Hashing;
import io.github.todosievnikolay.signalferry.config.Ids;
import io.github.todosievnikolay.signalferry.consumer.Consumer;
import io.github.todosievnikolay.signalferry.consumer.ConsumerService;
import io.github.todosievnikolay.signalferry.tenant.LimitService;
import io.github.todosievnikolay.signalferry.tenant.TenantLimits;
import io.github.todosievnikolay.signalferry.usage.UsageService;
import io.github.todosievnikolay.signalferry.web.ConflictException;
import io.github.todosievnikolay.signalferry.web.ContentTooLargeException;
import io.github.todosievnikolay.signalferry.web.InvalidRequestException;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import io.github.todosievnikolay.signalferry.web.Page;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@Service
public class MessageService {

    /** The event type of test events. */
    public static final String TEST_EVENT = "signalferry.test";

    private static final RowMapper<Message> MAPPER = (rs, row) -> new Message(rs.getObject("id", UUID.class),
            rs.getString("event_type"), rs.getString("body"), rs.getString("ordering_key"), rs.getString("idempotency_key"),
            rs.getObject("created_at", OffsetDateTime.class).toInstant());

    private final JdbcClient jdbc;
    private final ConsumerService consumers;
    private final JsonMapper json;
    private final ApplicationEventPublisher events;
    private final MessageAllowance allowance;
    private final LimitService limits;
    private final UsageService usage;
    private final TransactionTemplate transactions;
    private final EventCatalogue catalogue;
    private final DeliveryLines lines;

    MessageService(JdbcClient jdbc, ConsumerService consumers, JsonMapper json, ApplicationEventPublisher events,
            MessageAllowance allowance, LimitService limits, UsageService usage, TransactionTemplate transactions,
            EventCatalogue catalogue, DeliveryLines lines) {
        this.jdbc = jdbc;
        this.consumers = consumers;
        this.json = json;
        this.events = events;
        this.allowance = allowance;
        this.limits = limits;
        this.usage = usage;
        this.transactions = transactions;
        this.catalogue = catalogue;
        this.lines = lines;
    }

    /**
     * @param deliveries number of endpoints that will get the message
     * @param replayed   true if this idempotency key was seen before and nothing new was stored
     */
    public record Accepted(UUID id, int deliveries, boolean replayed) {
    }

    /**
     * Stores the message and one delivery per matching endpoint in a single transaction. When the caller gets an
     * answer, the work is on disk: a crash right after it loses nothing.
     *
     * @param orderingKey every endpoint gets the messages with the same key one after the other; null if order does not
     *                    matter
     */
    public Accepted accept(UUID tenantId, TenantLimits allowed, String consumerKey, String eventType, JsonNode payload,
            @Nullable String orderingKey, @Nullable String idempotencyKey) {
        return accept(tenantId, allowed, consumerKey, eventType, payload, orderingKey, idempotencyKey, false);
    }

    /**
     * The same for an event that somebody else has sent, see {@code SourceReceiver}.
     *
     * @param eventKey the id that the sender gives to this event, or null. It decides alone whether the event is a repetition:
     *                 a sender may well repeat an event in other words, and an error would only make it try again
     */
    public Accepted acceptReceived(UUID tenantId, TenantLimits allowed, String consumerKey, String eventType, JsonNode payload,
            @Nullable String eventKey) {
        return accept(tenantId, allowed, consumerKey, eventType, payload, null, eventKey, true);
    }

    private Accepted accept(UUID tenantId, TenantLimits allowed, String consumerKey, String eventType, JsonNode payload,
            @Nullable String orderingKey, @Nullable String idempotencyKey, boolean keyDecides) {
        String data = json.writeValueAsString(payload);
        if (data.getBytes(StandardCharsets.UTF_8).length > allowed.payloadBytes()) {
            throw new ContentTooLargeException("the payload is larger than " + allowed.payloadBytes() + " bytes");
        }
        allowance.take(tenantId, allowed);
        return transactions.execute(status ->
                store(tenantId, allowed, consumerKey, eventType, payload, data, orderingKey, idempotencyKey, keyDecides));
    }

    private Accepted store(UUID tenantId, TenantLimits allowed, String consumerKey, String eventType, JsonNode payload,
            String data, @Nullable String orderingKey, @Nullable String idempotencyKey, boolean keyDecides) {
        Consumer consumer = consumers.get(tenantId, consumerKey);
        UUID id = Ids.next();
        byte[] requestHash = Hashing.sha256(eventType + "\n" + data + (orderingKey == null ? "" : "\n" + orderingKey));
        if (orderingKey != null) {
            lines.lock(consumer.id(), orderingKey);
        }
        if (!insert(id, tenantId, consumer.id(), eventType, false, payload, orderingKey, idempotencyKey, requestHash)) {
            return replay(consumer, idempotencyKey, keyDecides ? null : requestHash);
        }
        int deliveries = queue(tenantId, id, orderingKey, matchingEndpoints(consumer.id(), eventType, payload)).size();
        usage.count(tenantId, allowed);
        return new Accepted(id, deliveries, false);
    }

    /**
     * Something that SignalFerry itself has to say. It belongs to the transaction of its reason. It is not counted and never
     * refused: the tenant has not sent it, and one of these messages says that no more are accepted.
     *
     * @param consumerId of the consumer for notices
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void sendNotice(UUID tenantId, UUID consumerId, NoticeType type, JsonNode data) {
        UUID id = Ids.next();
        insert(id, tenantId, consumerId, type.event(), false, data, null, null, Hashing.sha256(type.event()));
        queue(tenantId, id, null, matchingEndpoints(consumerId, type.event(), data));
    }

    public record TestEvent(UUID messageId, UUID deliveryId) {
    }

    /**
     * Sends a test to one endpoint only, whatever its event types and conditions are, so a new URL can be tried out.
     *
     * @param example the event whose example is sent; null for a short message of the type {@link #TEST_EVENT}
     */
    public TestEvent sendTest(UUID tenantId, String consumerKey, UUID endpointId, @Nullable String example) {
        Consumer consumer = consumers.get(tenantId, consumerKey);
        String eventType = example == null ? TEST_EVENT : example;
        JsonNode payload = example == null ? testPayload(json)
                : json.readTree(catalogue.findFor(tenantId, consumer, example).map(EventType::example).orElseThrow(
                        () -> new InvalidRequestException("the list of events has no example of " + example)));
        TenantLimits allowed = limits.of(tenantId);
        allowance.take(tenantId, allowed);
        return transactions.execute(status -> {
            TestEvent test = storeTest(tenantId, consumer, endpointId, eventType, payload);
            usage.count(tenantId, allowed);
            return test;
        });
    }

    private static JsonNode testPayload(JsonMapper json) {
        return json.createObjectNode().put("message", "This is a test event from SignalFerry.");
    }

    /** What {@link #sendTest} sends without an example. */
    public static String testBody(JsonMapper json, Instant time) {
        return json.writeValueAsString(Envelope.of(json, TEST_EVENT, time, true, testPayload(json)));
    }

    private TestEvent storeTest(UUID tenantId, Consumer consumer, UUID endpointId, String eventType, JsonNode payload) {
        String status = jdbc.sql("""
                        select status from endpoint where id = :id and consumer_id = :consumerId for key share""")
                .param("id", endpointId).param("consumerId", consumer.id())
                .query(String.class).optional().orElseThrow(() -> new NotFoundException("endpoint"));
        if (!status.equals("ACTIVE")) {
            throw new ConflictException("this endpoint is switched off; activate it first");
        }
        UUID id = Ids.next();
        insert(id, tenantId, consumer.id(), eventType, true, payload, null, null, Hashing.sha256(eventType));
        return new TestEvent(id, queue(tenantId, id, null, List.of(endpointId)).getFirst());
    }

    /** Two concurrent requests with one key: the second insert waits for the first transaction, then does nothing. */
    private boolean insert(UUID id, UUID tenantId, UUID consumerId, String eventType, boolean test, JsonNode payload,
            @Nullable String orderingKey, @Nullable String idempotencyKey, byte[] requestHash) {
        return jdbc.sql("""
                        insert into message (id, tenant_id, consumer_id, event_type, test, body, ordering_key,
                                             idempotency_key, request_hash)
                        values (:id, :tenantId, :consumerId, :eventType, :test, :body, :orderingKey, :idempotencyKey,
                                :requestHash)
                        on conflict (consumer_id, idempotency_key) where idempotency_key is not null do nothing""")
                .param("id", id).param("tenantId", tenantId).param("consumerId", consumerId)
                .param("eventType", eventType).param("test", test)
                // built once, so every retry sends the same bytes
                .param("body", json.writeValueAsString(Envelope.of(json, eventType, Instant.now(), test, payload)))
                .param("orderingKey", orderingKey).param("idempotencyKey", idempotencyKey)
                .param("requestHash", requestHash)
                .update() == 1;
    }

    /** @param requestHash null if it does not matter what the first request looked like */
    private Accepted replay(Consumer consumer, @Nullable String idempotencyKey, byte @Nullable [] requestHash) {
        record Original(UUID id, byte[] requestHash, int deliveries) {
        }
        Original original = jdbc.sql("""
                        select m.id, m.request_hash,
                               (select count(*) from delivery d where d.message_id = m.id) as deliveries
                        from message m where m.consumer_id = :consumerId and m.idempotency_key = :key""")
                .param("consumerId", consumer.id()).param("key", idempotencyKey)
                .query((rs, row) -> new Original(rs.getObject("id", UUID.class), rs.getBytes("request_hash"),
                        rs.getInt("deliveries")))
                .single();
        if (requestHash != null && !Arrays.equals(original.requestHash(), requestHash)) {
            throw new ConflictException("this idempotency key was already used with a different message");
        }
        return new Accepted(original.id(), original.deliveries(), true);
    }

    /** The share lock keeps an endpoint from being deleted between this query and the insert. */
    private List<UUID> matchingEndpoints(UUID consumerId, String eventType, JsonNode payload) {
        record Candidate(UUID id, @Nullable String conditions) {
        }
        return jdbc.sql("""
                        select e.id, e.conditions from endpoint e
                        where e.consumer_id = :consumerId and e.status <> 'DISABLED'
                          and (cardinality(e.event_types) = 0 or exists (
                              select 1 from unnest(e.event_types) as filter
                              where filter = :eventType
                                 or (right(filter, 2) = '.*' and starts_with(:eventType, left(filter, -1)))))
                        for key share""")
                .param("consumerId", consumerId).param("eventType", eventType)
                .query((rs, row) -> new Candidate(rs.getObject("id", UUID.class), rs.getString("conditions"))).list().stream()
                .filter(endpoint -> endpoint.conditions() == null
                        || Conditions.of(Conditions.fromJson(json, endpoint.conditions())).check(payload).sent())
                .map(Candidate::id).toList();
    }

    /**
     * With an ordering key the deliveries join the line of this key at their endpoints, which has to be locked.
     *
     * @return the ids of the new deliveries
     */
    private List<UUID> queue(UUID tenantId, UUID messageId, @Nullable String orderingKey, List<UUID> endpointIds) {
        if (endpointIds.isEmpty()) {
            return List.of();
        }
        List<UUID> ids = endpointIds.stream().map(endpoint -> Ids.next()).toList();
        jdbc.sql("""
                        insert into delivery (id, tenant_id, message_id, endpoint_id, status, ordering_key, turn, blocked)
                        select t.id, :tenantId, :messageId, t.endpoint_id, 'PENDING', :orderingKey,
                               case when :orderingKey::text is not null then nextval('delivery_turn') end,
                               :orderingKey::text is not null and exists (
                                   select 1 from delivery d
                                   where d.endpoint_id = t.endpoint_id and d.ordering_key = :orderingKey
                                     and d.status = 'PENDING')
                        from unnest(:ids, :endpointIds) as t(id, endpoint_id)""")
                .param("tenantId", tenantId).param("messageId", messageId).param("orderingKey", orderingKey)
                .param("ids", new SqlArrayValue("uuid", ids.toArray()))
                .param("endpointIds", new SqlArrayValue("uuid", endpointIds.toArray()))
                .update();
        events.publishEvent(new DeliveriesQueued(ids.size()));
        return ids;
    }

    public Page<Message> list(UUID tenantId, String consumerKey, @Nullable UUID cursor, int limit) {
        Consumer consumer = consumers.get(tenantId, consumerKey);
        return Page.of(jdbc.sql("""
                        select id, event_type, body, ordering_key, idempotency_key, created_at from message
                        where consumer_id = :consumerId and id < :cursor order by id desc limit :limit""")
                .param("consumerId", consumer.id()).param("cursor", cursor == null ? Page.START : cursor)
                .param("limit", limit + 1)
                .query(MAPPER).list(), limit, Message::id);
    }

    public Message get(UUID tenantId, UUID id) {
        return jdbc.sql("""
                        select id, event_type, body, ordering_key, idempotency_key, created_at from message
                        where id = :id and tenant_id = :tenantId""")
                .param("id", id).param("tenantId", tenantId)
                .query(MAPPER).optional().orElseThrow(() -> new NotFoundException("message"));
    }
}
