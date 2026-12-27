package io.github.todosievnikolay.signalferry.delivery;

import io.github.todosievnikolay.signalferry.activity.Action;
import io.github.todosievnikolay.signalferry.activity.ActivityLog;
import io.github.todosievnikolay.signalferry.config.Ids;
import io.github.todosievnikolay.signalferry.config.SignalFerryProperties;
import io.github.todosievnikolay.signalferry.message.DeliveryLines;
import io.github.todosievnikolay.signalferry.message.DeliveryLines.Line;
import io.github.todosievnikolay.signalferry.notice.EndpointNotices;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

/**
 * The work queue on top of the {@code delivery} table.
 *
 * <p>All times come from the clock of the database, so nodes with slightly different clocks cannot disagree about
 * which delivery is due or which lease has ended.
 */
@Component
class DeliveryQueue {

    /**
     * Picks endpoints first and their deliveries second. Reading the oldest deliveries directly would be simpler, but
     * then one dead endpoint with a long backlog would fill every batch and block all the others.
     *
     * <p>Tenants take turns: first the endpoint of every tenant that has waited longest, then everybody's second one.
     * {@code tenant_free} is what the tenant may still start on this node, and {@code before} is what its endpoints
     * earlier in the row already use of that.
     *
     * <p>SKIP LOCKED lets several nodes claim at the same time without waiting for each other or getting the same row.
     * A claim hides the delivery until the lease ends; if the node dies, the delivery shows up again by itself.
     *
     * <p>What is blocked waits for an earlier delivery in its line, see {@link DeliveryLines}.
     */
    private static final String CLAIM = """
            with busy as (
                select b.endpoint_id, b.in_flight, e.tenant_id
                from unnest(:busyIds, :busyCounts) as b(endpoint_id, in_flight)
                join endpoint e on e.id = b.endpoint_id
            ), busy_tenant as (
                select tenant_id, sum(in_flight) as in_flight from busy group by tenant_id
            ), waiting as (
                select e.id, due.oldest, due.amount, :perTenant - coalesce(t.in_flight, 0) as tenant_free,
                       row_number() over by_age as turn,
                       (sum(due.amount) over by_age - due.amount)::int as before
                from endpoint e
                left join busy b on b.endpoint_id = e.id
                left join busy_tenant t on t.tenant_id = e.tenant_id
                -- a failing endpoint gets a single trial request, not the full number
                cross join lateral (
                    select greatest(0, case when e.consecutive_failures >= :failureThreshold then 1 else :perEndpoint end
                                       - coalesce(b.in_flight, 0)) as free) slots
                cross join lateral (
                    select min(next_attempt_at) as oldest, count(*) as amount from (
                        select next_attempt_at from delivery d
                        where d.endpoint_id = e.id and d.status = 'PENDING' and not d.blocked and d.next_attempt_at <= now()
                        order by next_attempt_at
                        limit slots.free) d) due
                where e.status = 'ACTIVE'
                  and (e.circuit_open_until is null or e.circuit_open_until <= now())
                  and due.amount > 0
                window by_age as (partition by e.tenant_id order by due.oldest, e.id)
            ), ready as (
                select id, least(amount, tenant_free - before) as amount from waiting
                where before < tenant_free
                order by turn, oldest
                limit :batch
            ), picked as materialized (
                select d.id
                from ready r
                cross join lateral (
                    select id from delivery
                    where endpoint_id = r.id and status = 'PENDING' and not blocked and next_attempt_at <= now()
                    order by next_attempt_at
                    limit r.amount
                    for update skip locked) d
                limit :batch
            ), claimed as (
                update delivery d
                set lease_id = :leaseId,
                    next_attempt_at = now() + :leaseMs * interval '1 millisecond',
                    attempt_count = d.attempt_count + 1,
                    round_attempts = d.round_attempts + 1
                from picked where d.id = picked.id
                returning d.id, d.message_id, d.endpoint_id, d.ordering_key, d.attempt_count, d.round_attempts
            )
            select c.*, m.body, e.url, e.template, e.headers, e.consumer_id,
                   array(select s.ciphertext from endpoint_secret s
                         where s.endpoint_id = c.endpoint_id and (s.expires_at is null or s.expires_at > now())
                         order by s.created_at desc) as secrets
            from claimed c
            join message m on m.id = c.message_id
            join endpoint e on e.id = c.endpoint_id""";

    private final JdbcClient jdbc;
    private final DeliveryLines lines;
    private final SignalFerryProperties.Dispatcher dispatcher;
    private final ActivityLog log;
    private final EndpointNotices notices;
    private final SignalFerryProperties.Circuit circuit;

    DeliveryQueue(JdbcClient jdbc, DeliveryLines lines, SignalFerryProperties properties, ActivityLog log,
            EndpointNotices notices) {
        this.jdbc = jdbc;
        this.lines = lines;
        this.dispatcher = properties.dispatcher();
        this.circuit = properties.circuit();
        this.log = log;
        this.notices = notices;
    }

    /**
     * @param limit    the most deliveries to return
     * @param inFlight how many requests this node is making to each endpoint right now
     */
    @Transactional
    public List<ClaimedDelivery> claim(int limit, Map<UUID, Integer> inFlight) {
        List<Map.Entry<UUID, Integer>> busy = List.copyOf(inFlight.entrySet());
        UUID leaseId = UUID.randomUUID();
        return jdbc.sql(CLAIM)
                .param("busyIds", new SqlArrayValue("uuid", busy.stream().map(Map.Entry::getKey).toArray()))
                .param("busyCounts", new SqlArrayValue("int4", busy.stream().map(Map.Entry::getValue).toArray()))
                .param("failureThreshold", circuit.failureThreshold())
                .param("perEndpoint", dispatcher.maxInFlightPerEndpoint())
                .param("perTenant", dispatcher.maxInFlightPerTenant())
                .param("batch", limit)
                .param("leaseId", leaseId)
                .param("leaseMs", dispatcher.lease().toMillis())
                .query((rs, row) -> new ClaimedDelivery(rs.getObject("id", UUID.class), leaseId,
                        rs.getObject("message_id", UUID.class), rs.getObject("endpoint_id", UUID.class), line(rs),
                        rs.getString("url"), rs.getString("body"), rs.getString("template"),
                        rs.getBytes("headers"), secrets(rs), rs.getInt("attempt_count"), rs.getInt("round_attempts")))
                .list();
    }

    private static @Nullable Line line(ResultSet rs) throws SQLException {
        String orderingKey = rs.getString("ordering_key");
        return orderingKey == null ? null
                : new Line(rs.getObject("consumer_id", UUID.class), rs.getObject("endpoint_id", UUID.class), orderingKey);
    }

    private static List<byte[]> secrets(ResultSet rs) throws SQLException {
        Array array = rs.getArray("secrets");
        return List.of((byte[][]) array.getArray());
    }

    /**
     * Saves the result of an attempt and decides what happens next. If the delivery is finished, the next one in its line
     * may be sent.
     *
     * @param retryIn null if there is no next attempt
     * @param pause   break requested by the receiver, applied to the whole endpoint
     * @return false if the lease was lost: another node owns the delivery now, so this result is dropped
     */
    @Transactional
    public boolean complete(ClaimedDelivery delivery, AttemptResult result, @Nullable Duration retryIn, Duration pause) {
        if (delivery.line() != null) {
            lines.lock(List.of(delivery.line()));
        }
        // The endpoint row is always written before the delivery row. Deleting an endpoint locks them in the same
        // order, so the two cannot deadlock.
        updateHealth(delivery.endpointId(), result, pause);

        String status = result.delivered() ? "SUCCEEDED" : retryIn == null ? "FAILED" : "PENDING";
        int updated = jdbc.sql("""
                        update delivery
                        set status = :status, lease_id = null, last_status_code = :statusCode, last_error = :error,
                            next_attempt_at = now() + :retryMs * interval '1 millisecond',
                            completed_at = case when :status <> 'PENDING' then now() end
                        where id = :id and lease_id = :leaseId and status = 'PENDING'""")
                .param("status", status).param("statusCode", result.statusCode()).param("error", result.error())
                .param("retryMs", retryIn == null ? 0 : retryIn.toMillis())
                .param("id", delivery.id()).param("leaseId", delivery.leaseId())
                .update();
        if (updated == 0) {
            return false;
        }
        jdbc.sql("""
                        insert into delivery_attempt (id, delivery_id, number, outcome, status_code, error,
                                                      response_snippet, duration_ms, started_at)
                        values (:id, :deliveryId, :number, :outcome, :statusCode, :error, :snippet, :durationMs, :startedAt)""")
                .param("id", Ids.next()).param("deliveryId", delivery.id()).param("number", delivery.attemptNumber())
                .param("outcome", result.outcome().name()).param("statusCode", result.statusCode())
                .param("error", result.error()).param("snippet", result.responseSnippet())
                .param("durationMs", result.duration().toMillis())
                .param("startedAt", result.startedAt().atOffset(ZoneOffset.UTC))
                .update();
        if (delivery.line() != null && !status.equals("PENDING")) {
            lines.callNext(List.of(delivery.line()));
        }
        return true;
    }

    private void updateHealth(UUID endpointId, AttemptResult result, Duration pause) {
        if (result.outcome() == Outcome.INTERNAL_ERROR || result.outcome() == Outcome.TEMPLATE_FAILED) {
            return;
        }
        if (result.delivered()) {
            // The condition skips the write for healthy endpoints, which is nearly always the case. Somebody can have reset
            // the counter by hand, and then only this success shows that the endpoint works again.
            jdbc.sql("""
                            update endpoint
                            set consecutive_failures = 0, failing_since = null, circuit_open_until = null, reported = null,
                                noticed = null
                            where id = :id and (consecutive_failures > 0 or noticed is not null)
                            returning old.noticed is not null""").param("id", endpointId)
                    .query(Boolean.class).optional().filter(noticed -> noticed)
                    .ifPresent(noticed -> notices.worksAgain(endpointId));
            return;
        }
        if (result.gone()) {
            switchOff(endpointId, "the receiver answered 410 Gone", Duration.ZERO);
            return;
        }
        // Failures that arrive while the circuit is open belong to requests sent before it opened. Counting them would
        // punish the endpoint several times for one outage.
        jdbc.sql("""
                        update endpoint
                        set consecutive_failures = consecutive_failures + 1,
                            failing_since = coalesce(failing_since, now()),
                            circuit_open_until = now() + interval '1 millisecond' * greatest(:pauseMs,
                                case when consecutive_failures + 1 >= :threshold
                                     then least(:openMs * power(2, least(consecutive_failures + 1 - :threshold, 20)), :maxOpenMs)
                                     else 0 end)
                        where id = :id and (circuit_open_until is null or circuit_open_until <= now())""")
                .param("pauseMs", pause.toMillis()).param("threshold", circuit.failureThreshold())
                .param("openMs", circuit.openFor().toMillis()).param("maxOpenMs", circuit.maxOpenFor().toMillis())
                .param("id", endpointId).update();
        switchOff(endpointId, "the receiver has been failing for too long", circuit.disableAfter());
    }

    /** @param failingFor nothing happens if it has not been failing for this long */
    private void switchOff(UUID endpointId, String reason, Duration failingFor) {
        List<UUID> switchedOff = jdbc.sql("""
                        update endpoint e set status = 'DISABLED', updated_at = now(), status_reason = :reason
                        from consumer c
                        where e.id = :id and c.id = e.consumer_id and e.status = 'ACTIVE'
                          and coalesce(e.failing_since, now()) <= now() - :failingForMs * interval '1 millisecond'
                        returning e.tenant_id, c.key, e.url""")
                .param("reason", reason).param("failingForMs", failingFor.toMillis()).param("id", endpointId)
                .query((rs, row) -> {
                    log.add(rs.getObject("tenant_id", UUID.class), Action.ENDPOINT_SWITCHED_OFF, rs.getString("key"),
                            endpointId, rs.getString("url"), reason);
                    return endpointId;
                }).list();
        switchedOff.forEach(notices::switchedOff);
    }

    /** @param oldestAgeSeconds how long the oldest due delivery has been waiting: the best single sign of trouble */
    record Backlog(long due, double oldestAgeSeconds) {
    }

    Backlog backlog() {
        return jdbc.sql("""
                        select count(*) as due,
                               coalesce(extract(epoch from now() - min(d.next_attempt_at)), 0) as oldest_age
                        from delivery d join endpoint e on e.id = d.endpoint_id
                        where d.status = 'PENDING' and not d.blocked and d.next_attempt_at <= now() and e.status = 'ACTIVE'
                          and (e.circuit_open_until is null or e.circuit_open_until <= now())""")
                .query((rs, row) -> new Backlog(rs.getLong("due"), rs.getDouble("oldest_age"))).single();
    }
}
