package io.github.todosievnikolay.signalferry.delivery;

import io.github.todosievnikolay.signalferry.activity.Action;
import io.github.todosievnikolay.signalferry.activity.ActivityLog;
import io.github.todosievnikolay.signalferry.activity.Difference;
import io.github.todosievnikolay.signalferry.endpoint.EndpointService;
import io.github.todosievnikolay.signalferry.message.DeliveriesQueued;
import io.github.todosievnikolay.signalferry.message.DeliveryLines;
import io.github.todosievnikolay.signalferry.message.DeliveryLines.Line;
import io.github.todosievnikolay.signalferry.web.ConflictException;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import io.github.todosievnikolay.signalferry.web.Page;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** The delivery log and manual replays. */
@Service
public class DeliveryService {

    private static final String SELECT = """
            select d.id, d.message_id, d.endpoint_id, m.event_type, d.ordering_key, d.status, d.blocked, d.attempt_count,
                   d.next_attempt_at, d.last_status_code, d.last_error, d.created_at, d.completed_at
            from delivery d join message m on m.id = d.message_id
            where d.tenant_id = :tenantId\s""";

    private static final String RUNNING = "an attempt is running right now; wait for its result first";

    /** What {@code lastError} says after {@link #skip}. */
    public static final String SKIPPED = "skipped";

    private final JdbcClient jdbc;
    private final EndpointService endpoints;
    private final DeliveryLines lines;
    private final TransactionTemplate transactions;
    private final ApplicationEventPublisher events;
    private final ActivityLog log;

    DeliveryService(JdbcClient jdbc, EndpointService endpoints, DeliveryLines lines,
            TransactionTemplate transactions, ApplicationEventPublisher events, ActivityLog log) {
        this.jdbc = jdbc;
        this.endpoints = endpoints;
        this.lines = lines;
        this.transactions = transactions;
        this.events = events;
        this.log = log;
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

    /**
     * Sends a delivery again, whether it has failed, succeeded or is waiting for its next attempt. If it was finished and
     * has an ordering key, it joins its line again, at its old place.
     */
    @Transactional
    public Delivery retry(UUID tenantId, UUID id) {
        lockLine(tenantId, id);
        if (find(tenantId, id).blocked()) {
            throw new ConflictException("an earlier event with the same ordering key comes first");
        }
        // a lease that has not ended means that a request is running at this moment
        int updated = jdbc.sql("""
                        update delivery d
                        set status = 'PENDING', round_attempts = 0, next_attempt_at = now(), lease_id = null,
                            completed_at = null,
                            blocked = d.ordering_key is not null and exists (
                                select 1 from delivery other
                                where other.endpoint_id = d.endpoint_id and other.ordering_key = d.ordering_key
                                  and other.status = 'PENDING' and other.id <> d.id and not other.blocked)
                        where id = :id and (status <> 'PENDING' or lease_id is null or next_attempt_at <= now())""")
                .param("id", id).update();
        if (updated == 0) {
            throw new ConflictException(RUNNING);
        }
        events.publishEvent(new DeliveriesQueued(1));
        return find(tenantId, id);
    }

    /**
     * Gives a delivery up before all attempts are used. An event that a receiver will never accept would otherwise hold up
     * the ones behind it for days.
     */
    @Transactional
    public Delivery skip(UUID tenantId, UUID id) {
        Optional<Line> line = lockLine(tenantId, id);
        int updated = jdbc.sql("""
                        update delivery
                        set status = 'FAILED', blocked = false, lease_id = null, completed_at = now(), last_error = :error
                        where id = :id and status = 'PENDING' and (lease_id is null or next_attempt_at <= now())""")
                .param("id", id).param("error", SKIPPED).update();
        if (updated == 0) {
            throw new ConflictException(find(tenantId, id).status() == Delivery.Status.PENDING ? RUNNING
                    : "this delivery is already finished");
        }
        line.ifPresent(it -> lines.callNext(List.of(it)));
        Delivery skipped = find(tenantId, id);
        jdbc.sql("select c.key, e.url from endpoint e join consumer c on c.id = e.consumer_id where e.id = :id")
                .param("id", skipped.endpointId())
                .query(rs -> {
                    log.add(tenantId, Action.DELIVERY_SKIPPED, rs.getString("key"), skipped.endpointId(), rs.getString("url"),
                            skipped.eventType() + ", delivery " + id);
                });
        return skipped;
    }

    /**
     * After an outage of the receiver: sends everything again that failed for good since the given time. Events with the
     * same ordering key go again in their old order, and before the ones that are still waiting.
     */
    public int replayFailed(UUID tenantId, String consumerKey, UUID endpointId, Instant since) {
        String url = endpoints.get(tenantId, consumerKey, endpointId).url();
        int replayed = transactions.execute(status -> {
            // There can be more lines than one transaction can lock, so they all are blocked at first.
            int updated = jdbc.sql("""
                            update delivery
                            set status = 'PENDING', round_attempts = 0, next_attempt_at = now(), completed_at = null,
                                blocked = ordering_key is not null
                            where endpoint_id = :endpointId and status = 'FAILED' and created_at >= :since""")
                    .param("endpointId", endpointId).param("since", since.atOffset(ZoneOffset.UTC)).update();
            if (updated > 0) {
                log.add(tenantId, Action.DELIVERIES_REPLAYED, consumerKey, endpointId, url, (updated == 1 ? "1 delivery"
                        : updated + " deliveries") + " since " + Difference.time(since));
                events.publishEvent(new DeliveriesQueued(updated));
            }
            return updated;
        });
        if (replayed > 0) {
            lines.repair(endpointId);
        }
        return replayed;
    }

    /** @return empty if the delivery has no ordering key */
    private Optional<Line> lockLine(UUID tenantId, UUID id) {
        find(tenantId, id);
        Optional<Line> line = jdbc.sql("""
                        select m.consumer_id, d.endpoint_id, d.ordering_key
                        from delivery d join message m on m.id = d.message_id
                        where d.id = :id and d.ordering_key is not null""")
                .param("id", id)
                .query((rs, row) -> new Line(rs.getObject("consumer_id", UUID.class),
                        rs.getObject("endpoint_id", UUID.class), rs.getString("ordering_key")))
                .optional();
        line.ifPresent(it -> lines.lock(List.of(it)));
        return line;
    }

    private Delivery find(UUID tenantId, UUID id) {
        return jdbc.sql(SELECT + "and d.id = :id").param("tenantId", tenantId).param("id", id)
                .query(DeliveryService::map).optional().orElseThrow(() -> new NotFoundException("delivery"));
    }

    private static Delivery map(ResultSet rs, int row) throws SQLException {
        Delivery.Status status = Delivery.Status.valueOf(rs.getString("status"));
        boolean blocked = rs.getBoolean("blocked");
        OffsetDateTime completedAt = rs.getObject("completed_at", OffsetDateTime.class);
        return new Delivery(rs.getObject("id", UUID.class), rs.getObject("message_id", UUID.class),
                rs.getObject("endpoint_id", UUID.class), rs.getString("event_type"),
                rs.getString("ordering_key"), status, blocked, rs.getInt("attempt_count"),
                status == Delivery.Status.PENDING && !blocked ? rs.getObject("next_attempt_at", OffsetDateTime.class).toInstant() : null,
                rs.getObject("last_status_code", Integer.class), rs.getString("last_error"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                completedAt == null ? null : completedAt.toInstant());
    }
}
