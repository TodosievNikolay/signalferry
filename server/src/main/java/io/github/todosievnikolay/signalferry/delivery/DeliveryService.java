package io.github.todosievnikolay.signalferry.delivery;

import io.github.todosievnikolay.signalferry.endpoint.EndpointService;
import io.github.todosievnikolay.signalferry.message.DeliveriesQueued;
import io.github.todosievnikolay.signalferry.web.ConflictException;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import io.github.todosievnikolay.signalferry.web.Page;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The delivery log and manual replays. */
@Service
public class DeliveryService {

    private static final String SELECT = """
            select d.id, d.message_id, d.endpoint_id, m.event_type, d.status, d.attempt_count, d.next_attempt_at,
                   d.last_status_code, d.last_error, d.created_at, d.completed_at
            from delivery d join message m on m.id = d.message_id
            where d.tenant_id = :tenantId\s""";

    private final JdbcClient jdbc;
    private final EndpointService endpoints;
    private final ApplicationEventPublisher events;

    DeliveryService(JdbcClient jdbc, EndpointService endpoints, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.endpoints = endpoints;
        this.events = events;
    }

    record Filter(@Nullable UUID messageId, @Nullable UUID endpointId, Delivery.@Nullable Status status) {
    }

    Page<Delivery> list(UUID tenantId, Filter filter, @Nullable UUID cursor, int limit) {
        // only the conditions that are needed, so PostgreSQL can use the matching index
        StringBuilder sql = new StringBuilder(SELECT).append("and d.id < :cursor");
        if (filter.messageId() != null) {
            sql.append(" and d.message_id = :messageId");
        }
        if (filter.endpointId() != null) {
            sql.append(" and d.endpoint_id = :endpointId");
        }
        if (filter.status() != null) {
            sql.append(" and d.status = :status");
        }
        JdbcClient.StatementSpec query = jdbc.sql(sql.append(" order by d.id desc limit :limit").toString())
                .param("tenantId", tenantId).param("cursor", cursor == null ? Page.START : cursor)
                .param("limit", limit + 1);
        if (filter.messageId() != null) {
            query = query.param("messageId", filter.messageId());
        }
        if (filter.endpointId() != null) {
            query = query.param("endpointId", filter.endpointId());
        }
        if (filter.status() != null) {
            query = query.param("status", filter.status().name());
        }
        return Page.of(query.query(DeliveryService::map).list(), limit, Delivery::id);
    }

    public Delivery.Details get(UUID tenantId, UUID id) {
        Delivery delivery = find(tenantId, id);
        List<Delivery.Attempt> attempts = jdbc.sql("""
                        select number, outcome, status_code, error, response_snippet, duration_ms, started_at
                        from delivery_attempt where delivery_id = :id order by number""")
                .param("id", id)
                .query((rs, row) -> new Delivery.Attempt(rs.getInt("number"), Outcome.valueOf(rs.getString("outcome")),
                        rs.getObject("status_code", Integer.class), rs.getString("error"),
                        rs.getString("response_snippet"), rs.getInt("duration_ms"),
                        rs.getObject("started_at", OffsetDateTime.class).toInstant()))
                .list();
        return new Delivery.Details(delivery, attempts);
    }

    /** Sends a delivery again, whether it has failed, succeeded or is waiting for its next attempt. */
    @Transactional
    public Delivery retry(UUID tenantId, UUID id) {
        find(tenantId, id);
        // a lease that has not ended means that a request is running at this moment
        int updated = jdbc.sql("""
                        update delivery
                        set status = 'PENDING', round_attempts = 0, next_attempt_at = now(), lease_id = null,
                            completed_at = null
                        where id = :id and (status <> 'PENDING' or lease_id is null or next_attempt_at <= now())""")
                .param("id", id).update();
        if (updated == 0) {
            throw new ConflictException("an attempt is running right now");
        }
        events.publishEvent(new DeliveriesQueued(1));
        return find(tenantId, id);
    }

    /** After an outage of the receiver: sends everything again that failed for good since the given time. */
    @Transactional
    public int replayFailed(UUID tenantId, String consumerKey, UUID endpointId, Instant since) {
        endpoints.get(tenantId, consumerKey, endpointId);
        int replayed = jdbc.sql("""
                        update delivery
                        set status = 'PENDING', round_attempts = 0, next_attempt_at = now(), completed_at = null
                        where endpoint_id = :endpointId and status = 'FAILED' and created_at >= :since""")
                .param("endpointId", endpointId).param("since", since.atOffset(ZoneOffset.UTC)).update();
        if (replayed > 0) {
            events.publishEvent(new DeliveriesQueued(replayed));
        }
        return replayed;
    }

    private Delivery find(UUID tenantId, UUID id) {
        return jdbc.sql(SELECT + "and d.id = :id").param("tenantId", tenantId).param("id", id)
                .query(DeliveryService::map).optional().orElseThrow(() -> new NotFoundException("delivery"));
    }

    private static Delivery map(ResultSet rs, int row) throws SQLException {
        Delivery.Status status = Delivery.Status.valueOf(rs.getString("status"));
        OffsetDateTime completedAt = rs.getObject("completed_at", OffsetDateTime.class);
        return new Delivery(rs.getObject("id", UUID.class), rs.getObject("message_id", UUID.class),
                rs.getObject("endpoint_id", UUID.class), rs.getString("event_type"), status, rs.getInt("attempt_count"),
                status == Delivery.Status.PENDING ? rs.getObject("next_attempt_at", OffsetDateTime.class).toInstant() : null,
                rs.getObject("last_status_code", Integer.class), rs.getString("last_error"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                completedAt == null ? null : completedAt.toInstant());
    }
}
