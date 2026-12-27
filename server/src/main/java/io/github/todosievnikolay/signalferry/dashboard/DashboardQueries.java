package io.github.todosievnikolay.signalferry.dashboard;

import io.github.todosievnikolay.signalferry.config.Ids;
import io.github.todosievnikolay.signalferry.delivery.Delivery;
import io.github.todosievnikolay.signalferry.endpoint.EndpointStatus;
import io.github.todosievnikolay.signalferry.message.EventTypes;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import io.github.todosievnikolay.signalferry.web.Page;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.stream.IntStream;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Component;

/** Reads what only the pages need: joins and sums. Everything that changes data goes through the services. */
@Component
class DashboardQueries {

    private static final String DELIVERY = """
            select d.id, d.message_id, m.event_type, m.test, d.endpoint_id, e.url, c.key as consumer_key, d.ordering_key,
                   d.status, d.blocked,
                   d.lease_id is not null and d.next_attempt_at > now() as leased, d.attempt_count, d.next_attempt_at,
                   d.last_status_code, d.last_error, d.created_at, e.status as endpoint_status, e.circuit_open_until
            from delivery d
            join message m on m.id = d.message_id
            join endpoint e on e.id = d.endpoint_id
            join consumer c on c.id = e.consumer_id
            where d.tenant_id = :tenantId\s""";

    private final JdbcClient jdbc;

    DashboardQueries(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /**
     * What the overview is about. A week matters, because with the default schedule a delivery fails for good only after
     * about three days: a single day would never show it.
     */
    public enum Range {
        DAY("24 hours", 24, Duration.ofHours(1)),
        WEEK("7 days", 28, Duration.ofHours(6));

        private final String label;
        private final int slots;
        private final Duration step;

        Range(String label, int slots, Duration step) {
            this.label = label;
            this.slots = slots;
            this.step = step;
        }

        public String label() {
            return label;
        }

        /** The start of the first slot; the last one contains the current moment. */
        Instant from(Instant now) {
            long step = this.step.toMillis();
            return Instant.ofEpochMilli(now.toEpochMilli() / step * step).minus(this.step.multipliedBy(slots - 1));
        }
    }

    /** @param open neither delivered nor failed for good: waiting, being sent or being retried */
    public record Slot(Instant start, Instant end, long delivered, long open, long failed) {

        public long total() {
            return delivered + open + failed;
        }
    }

    /** @param firstTry how many of the delivered ones needed a single attempt */
    public record Period(Range range, List<Slot> slots, long delivered, long open, long failed, long firstTry) {

        public long total() {
            return delivered + open + failed;
        }
    }

    /** Counts deliveries by the time they were created and by their state now. */
    Period period(UUID tenantId, Range range) {
        record Row(Slot slot, long firstTry) {
        }
        Instant from = range.from(Instant.now());
        List<Row> rows = jdbc.sql("""
                        select date_bin(:stepMs * interval '1 millisecond', created_at, :from) as slot,
                               count(*) filter (where status = 'SUCCEEDED') as delivered,
                               count(*) filter (where status = 'PENDING') as open,
                               count(*) filter (where status = 'FAILED') as failed,
                               count(*) filter (where status = 'SUCCEEDED' and attempt_count = 1) as first_try
                        from delivery
                        where tenant_id = :tenantId and id >= :fromId and created_at >= :from
                        group by 1""")
                .param("tenantId", tenantId).param("stepMs", range.step.toMillis())
                .param("fromId", lowestId(from)).param("from", from.atOffset(ZoneOffset.UTC))
                .query((rs, row) -> {
                    Instant start = rs.getObject("slot", OffsetDateTime.class).toInstant();
                    return new Row(new Slot(start, start.plus(range.step), rs.getLong("delivered"), rs.getLong("open"),
                            rs.getLong("failed")), rs.getLong("first_try"));
                })
                .list();
        Map<Instant, Slot> byStart = new HashMap<>();
        rows.forEach(row -> byStart.put(row.slot().start(), row.slot()));
        List<Slot> slots = IntStream.range(0, range.slots).mapToObj(i -> from.plus(range.step.multipliedBy(i)))
                .map(start -> byStart.getOrDefault(start, new Slot(start, start.plus(range.step), 0, 0, 0))).toList();
        return new Period(range, slots, slots.stream().mapToLong(Slot::delivered).sum(),
                slots.stream().mapToLong(Slot::open).sum(), slots.stream().mapToLong(Slot::failed).sum(),
                rows.stream().mapToLong(Row::firstTry).sum());
    }

    /** What a new tenant has done already. */
    public record Setup(boolean key, boolean consumer, boolean endpoint, boolean message) {

        public boolean complete() {
            return key && consumer && endpoint && message;
        }
    }

    Setup setup(UUID tenantId) {
        return jdbc.sql("""
                        select exists (select 1 from api_key where tenant_id = :id and revoked_at is null) as key,
                               exists (select 1 from consumer where tenant_id = :id) as consumer,
                               exists (select 1 from endpoint where tenant_id = :id) as endpoint,
                               exists (select 1 from delivery where tenant_id = :id) as message""")
                .param("id", tenantId)
                .query((rs, row) -> new Setup(rs.getBoolean("key"), rs.getBoolean("consumer"),
                        rs.getBoolean("endpoint"), rs.getBoolean("message")))
                .single();
    }

    public record Trouble(UUID id, String consumerKey, String url, EndpointState state, @Nullable String reason,
            int consecutiveFailures, @Nullable Instant failingSince, @Nullable Instant circuitOpenUntil) {
    }

    /** Endpoints that somebody should look at, the ones that are switched off first. */
    List<Trouble> troubles(UUID tenantId, int limit) {
        return jdbc.sql("""
                        select e.id, c.key, e.url, e.status, e.status_reason, e.consecutive_failures, e.failing_since,
                               e.circuit_open_until
                        from endpoint e join consumer c on c.id = e.consumer_id
                        where e.tenant_id = :tenantId
                          and (e.status = 'DISABLED' or (e.status = 'ACTIVE' and e.consecutive_failures > 0))
                        order by e.status = 'DISABLED' desc, e.failing_since
                        limit :limit""")
                .param("tenantId", tenantId).param("limit", limit)
                .query((rs, row) -> new Trouble(rs.getObject("id", UUID.class), rs.getString("key"),
                        rs.getString("url"), EndpointState.of(EndpointStatus.valueOf(rs.getString("status")),
                                rs.getInt("consecutive_failures"), instant(rs, "circuit_open_until")),
                        rs.getString("status_reason"), rs.getInt("consecutive_failures"),
                        instant(rs, "failing_since"), instant(rs, "circuit_open_until")))
                .list();
    }

    public record ConsumerRow(UUID id, String key, String name, long endpoints, Instant createdAt) {
    }

    Page<ConsumerRow> consumers(UUID tenantId, String search, @Nullable UUID cursor, int limit) {
        // position() instead of LIKE: people may search for % and _
        return Page.of(jdbc.sql("""
                        select c.id, c.key, c.name, c.created_at,
                               (select count(*) from endpoint e where e.consumer_id = c.id) as endpoints
                        from consumer c
                        where c.tenant_id = :tenantId and c.id < :cursor
                          and (:search = '' or position(lower(:search) in lower(c.key || ' ' || c.name)) > 0)
                        order by c.id desc limit :limit""")
                .param("tenantId", tenantId).param("search", search)
                .param("cursor", cursor == null ? Page.START : cursor).param("limit", limit + 1)
                .query((rs, row) -> new ConsumerRow(rs.getObject("id", UUID.class), rs.getString("key"),
                        rs.getString("name"), rs.getLong("endpoints"),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant()))
                .list(), limit, ConsumerRow::id);
    }

    /**
     * An event that has come in through a source.
     *
     * @param deliveries how many endpoints get it
     * @param deliveryId one of them, or null if there is none
     */
    public record ReceivedEvent(UUID id, String type, Instant at, long deliveries, @Nullable UUID deliveryId) {
    }

    /**
     * The latest ones, if they are among the last messages of the consumer: a source that has been quiet for months must not
     * make the page read all of them.
     */
    List<ReceivedEvent> received(UUID tenantId, String consumerKey, String source, int limit) {
        return jdbc.sql("""
                        select m.id, m.event_type, m.created_at, d.amount, d.id as delivery_id
                        from (select l.id, l.event_type, l.created_at
                              from (select id, event_type, created_at from message
                                    where consumer_id = (select id from consumer where tenant_id = :tenantId and key = :consumer)
                                    order by id desc limit 1000) l
                              where starts_with(l.event_type, :prefix) order by l.id desc limit :limit) m
                        cross join lateral (
                            select count(*) as amount, max(id::text)::uuid as id from delivery where message_id = m.id) d
                        order by m.id desc""")
                .param("tenantId", tenantId).param("consumer", consumerKey).param("prefix", source + ".").param("limit", limit)
                .query((rs, row) -> new ReceivedEvent(rs.getObject("id", UUID.class), rs.getString("event_type"),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant(), rs.getLong("amount"),
                        rs.getObject("delivery_id", UUID.class)))
                .list();
    }

    public record Counts(long delivered, long open, long failed) {

        static final Counts NONE = new Counts(0, 0, 0);
    }

    /** Deliveries of the last 24 hours. */
    Map<UUID, Counts> counts(Collection<UUID> endpointIds) {
        Map<UUID, Counts> counts = new HashMap<>();
        jdbc.sql("""
                        select t.id, s.delivered, s.open, s.failed
                        from unnest(:ids) as t(id) cross join lateral (
                            select count(*) filter (where d.status = 'SUCCEEDED') as delivered,
                                   count(*) filter (where d.status = 'PENDING') as open,
                                   count(*) filter (where d.status = 'FAILED') as failed
                            from delivery d where d.endpoint_id = t.id and d.id >= :fromId) s""")
                .param("ids", new SqlArrayValue("uuid", endpointIds.toArray()))
                .param("fromId", Ids.lowestAt(Instant.now().minus(Duration.ofHours(24))))
                .query(rs -> {
                    counts.put(rs.getObject("id", UUID.class),
                            new Counts(rs.getLong("delivered"), rs.getLong("open"), rs.getLong("failed")));
                });
        return counts;
    }

    record DeliveryFilter(@Nullable String consumerKey, @Nullable UUID endpointId, Delivery.@Nullable Status status) {
    }

    Page<DeliveryRow> deliveries(UUID tenantId, DeliveryFilter filter, @Nullable UUID cursor, int limit) {
        StringBuilder sql = new StringBuilder(DELIVERY).append("and d.id < :cursor");
        if (filter.consumerKey() != null) {
            sql.append(" and c.key = :consumerKey");
        }
        if (filter.endpointId() != null) {
            sql.append(" and d.endpoint_id = :endpointId");
        }
        if (filter.status() != null) {
            // Not a parameter, because PostgreSQL uses the partial index delivery_failed only if it can see the value.
            // The text is the name of an enum constant and never comes from the request.
            sql.append(" and d.status = '").append(filter.status().name()).append("'");
        }
        JdbcClient.StatementSpec query = jdbc.sql(sql.append(" order by d.id desc limit :limit").toString())
                .param("tenantId", tenantId).param("cursor", cursor == null ? Page.START : cursor)
                .param("limit", limit + 1);
        if (filter.consumerKey() != null) {
            query = query.param("consumerKey", filter.consumerKey());
        }
        if (filter.endpointId() != null) {
            query = query.param("endpointId", filter.endpointId());
        }
        return Page.of(query.query(DashboardQueries::delivery).list(), limit, DeliveryRow::id);
    }

    DeliveryRow delivery(UUID tenantId, UUID id) {
        return jdbc.sql(DELIVERY + "and d.id = :id").param("tenantId", tenantId).param("id", id)
                .query(DashboardQueries::delivery).optional().orElseThrow(() -> new NotFoundException("delivery"));
    }

    record SentEvent(UUID messageId, String eventType, String body) {
    }

    /** The last real event for this endpoint; tests do not count. */
    Optional<SentEvent> latestEvent(UUID endpointId) {
        return jdbc.sql("""
                        select m.id, m.event_type, m.body
                        from (select id, message_id from delivery where endpoint_id = :endpointId order by id desc limit 50) d
                        join message m on m.id = d.message_id
                        where not m.test order by d.id desc limit 1""")
                .param("endpointId", endpointId)
                .query((rs, row) -> new SentEvent(rs.getObject("id", UUID.class), rs.getString("event_type"), rs.getString("body")))
                .optional();
    }

    record PastEvent(UUID messageId, String eventType, Instant createdAt, String body) {
    }

    /**
     * The last real events for a consumer, also those that no endpoint has got; newest first.
     *
     * @param eventTypes of an endpoint; the events that it does not want are left out
     */
    List<PastEvent> latestEvents(UUID consumerId, List<String> eventTypes, int limit) {
        record Head(UUID id, String eventType, boolean test) {
        }
        // the bodies can be large, so only those that are needed are read
        UUID[] ids = jdbc.sql("""
                        select id, event_type, test from message where consumer_id = :consumerId order by id desc limit 200""")
                .param("consumerId", consumerId)
                .query((rs, row) -> new Head(rs.getObject("id", UUID.class), rs.getString("event_type"), rs.getBoolean("test")))
                .list().stream().filter(head -> !head.test() && EventTypes.matches(eventTypes, head.eventType()))
                .limit(limit).map(Head::id).toArray(UUID[]::new);
        return jdbc.sql("select id, event_type, created_at, body from message where id = any(:ids) order by id desc")
                .param("ids", new SqlArrayValue("uuid", (Object[]) ids))
                .query((rs, row) -> new PastEvent(rs.getObject("id", UUID.class), rs.getString("event_type"),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant(), rs.getString("body"))).list();
    }

    /** @param changedAt null if there has never been a template */
    record EndpointTemplate(@Nullable String text, @Nullable Instant changedAt) {
    }

    EndpointTemplate template(UUID endpointId) {
        return jdbc.sql("select template, template_changed_at from endpoint where id = :id").param("id", endpointId)
                .query((rs, row) -> new EndpointTemplate(rs.getString("template"), instant(rs, "template_changed_at"))).single();
    }

    /** The first delivery in a line, for which all the others wait. */
    record First(UUID id, String eventType) {
    }

    /** @return empty if this delivery is the first one itself, or is not in a line any more */
    Optional<First> firstInLine(DeliveryRow row) {
        if (row.orderingKey() == null || !row.blocked()) {
            return Optional.empty();
        }
        return jdbc.sql("""
                        select d.id, m.event_type from delivery d join message m on m.id = d.message_id
                        where d.endpoint_id = :endpointId and d.ordering_key = :orderingKey and d.status = 'PENDING'
                          and not d.blocked""")
                .param("endpointId", row.endpointId()).param("orderingKey", row.orderingKey())
                .query((rs, n) -> new First(rs.getObject("id", UUID.class), rs.getString("event_type"))).optional();
    }

    /** The clocks of two nodes may differ a little; the exact condition is on created_at. */
    private static UUID lowestId(Instant from) {
        return Ids.lowestAt(from.minus(Duration.ofMinutes(5)));
    }

    private static DeliveryRow delivery(ResultSet rs, int row) throws SQLException {
        return new DeliveryRow(rs.getObject("id", UUID.class), rs.getObject("message_id", UUID.class),
                rs.getString("event_type"), rs.getBoolean("test"), rs.getObject("endpoint_id", UUID.class), rs.getString("url"),
                rs.getString("consumer_key"), rs.getString("ordering_key"),
                Delivery.Status.valueOf(rs.getString("status")), rs.getBoolean("blocked"), rs.getBoolean("leased"),
                rs.getInt("attempt_count"), rs.getObject("next_attempt_at", OffsetDateTime.class).toInstant(),
                rs.getObject("last_status_code", Integer.class), rs.getString("last_error"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                EndpointStatus.valueOf(rs.getString("endpoint_status")), instant(rs, "circuit_open_until"));
    }

    private static @Nullable Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
