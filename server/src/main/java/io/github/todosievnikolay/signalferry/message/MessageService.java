package io.github.todosievnikolay.signalferry.message;

import io.github.todosievnikolay.signalferry.config.Hashing;
import io.github.todosievnikolay.signalferry.config.Ids;
import io.github.todosievnikolay.signalferry.consumer.Consumer;
import io.github.todosievnikolay.signalferry.consumer.ConsumerService;
import io.github.todosievnikolay.signalferry.web.ConflictException;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import io.github.todosievnikolay.signalferry.web.Page;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.temporal.ChronoUnit;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

@Service
public class MessageService {

    private static final RowMapper<Message> MAPPER = (rs, row) -> new Message(rs.getObject("id", UUID.class),
            rs.getString("event_type"), rs.getString("body"), rs.getString("idempotency_key"),
            rs.getObject("created_at", OffsetDateTime.class).toInstant());

    private final JdbcClient jdbc;
    private final ConsumerService consumers;
    private final JsonMapper json;
    private final ApplicationEventPublisher events;

    MessageService(JdbcClient jdbc, ConsumerService consumers, JsonMapper json, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.consumers = consumers;
        this.json = json;
        this.events = events;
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
     */
    @Transactional
    public Accepted accept(UUID tenantId, String consumerKey, String eventType, JsonNode payload,
            @Nullable String idempotencyKey) {
        Consumer consumer = consumers.get(tenantId, consumerKey);
        UUID id = Ids.next();
        String data = json.writeValueAsString(payload);
        byte[] requestHash = Hashing.sha256(eventType + "\n" + data);

        // Two concurrent requests with one key: the second insert waits for the first transaction, then does nothing.
        int inserted = jdbc.sql("""
                        insert into message (id, tenant_id, consumer_id, event_type, body, idempotency_key, request_hash)
                        values (:id, :tenantId, :consumerId, :eventType, :body, :idempotencyKey, :requestHash)
                        on conflict (consumer_id, idempotency_key) where idempotency_key is not null do nothing""")
                .param("id", id).param("tenantId", tenantId).param("consumerId", consumer.id())
                .param("eventType", eventType).param("body", envelope(eventType, payload))
                .param("idempotencyKey", idempotencyKey).param("requestHash", requestHash)
                .update();
        if (inserted == 0) {
            return replay(consumer, idempotencyKey, requestHash);
        }

        int deliveries = fanOut(tenantId, consumer, id, eventType);
        if (deliveries > 0) {
            events.publishEvent(new DeliveriesQueued(deliveries));
        }
        return new Accepted(id, deliveries, false);
    }

    /** The body format recommended by Standard Webhooks. It is built once, so every retry sends the same bytes. */
    private String envelope(String eventType, JsonNode payload) {
        ObjectNode envelope = json.createObjectNode();
        envelope.put("type", eventType);
        envelope.put("timestamp", Instant.now().truncatedTo(ChronoUnit.MILLIS).toString());
        envelope.set("data", payload);
        return json.writeValueAsString(envelope);
    }

    private Accepted replay(Consumer consumer, @Nullable String idempotencyKey, byte[] requestHash) {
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
        if (!Arrays.equals(original.requestHash(), requestHash)) {
            throw new ConflictException("this idempotency key was already used with a different message");
        }
        return new Accepted(original.id(), original.deliveries(), true);
    }

    private int fanOut(UUID tenantId, Consumer consumer, UUID messageId, String eventType) {
        // the share lock keeps an endpoint from being deleted between this query and the insert
        List<UUID> endpointIds = jdbc.sql("""
                        select e.id from endpoint e
                        where e.consumer_id = :consumerId and e.status <> 'DISABLED'
                          and (cardinality(e.event_types) = 0 or exists (
                              select 1 from unnest(e.event_types) as filter
                              where filter = :eventType
                                 or (right(filter, 2) = '.*' and starts_with(:eventType, left(filter, -1)))))
                        for key share""")
                .param("consumerId", consumer.id()).param("eventType", eventType)
                .query(UUID.class).list();
        if (endpointIds.isEmpty()) {
            return 0;
        }
        return jdbc.sql("""
                        insert into delivery (id, tenant_id, message_id, endpoint_id, status)
                        select t.id, :tenantId, :messageId, t.endpoint_id, 'PENDING'
                        from unnest(:ids, :endpointIds) as t(id, endpoint_id)""")
                .param("tenantId", tenantId).param("messageId", messageId)
                .param("ids", new SqlArrayValue("uuid", endpointIds.stream().map(endpoint -> Ids.next()).toArray()))
                .param("endpointIds", new SqlArrayValue("uuid", endpointIds.toArray()))
                .update();
    }

    public Page<Message> list(UUID tenantId, String consumerKey, @Nullable UUID cursor, int limit) {
        Consumer consumer = consumers.get(tenantId, consumerKey);
        return Page.of(jdbc.sql("""
                        select id, event_type, body, idempotency_key, created_at from message
                        where consumer_id = :consumerId and id < :cursor order by id desc limit :limit""")
                .param("consumerId", consumer.id()).param("cursor", cursor == null ? Page.START : cursor)
                .param("limit", limit + 1)
                .query(MAPPER).list(), limit, Message::id);
    }

    public Message get(UUID tenantId, UUID id) {
        return jdbc.sql("""
                        select id, event_type, body, idempotency_key, created_at from message
                        where id = :id and tenant_id = :tenantId""")
                .param("id", id).param("tenantId", tenantId)
                .query(MAPPER).optional().orElseThrow(() -> new NotFoundException("message"));
    }
}
