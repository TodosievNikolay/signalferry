package io.github.todosievnikolay.signalferry.delivery;

import io.github.todosievnikolay.signalferry.config.Ids;
import io.github.todosievnikolay.signalferry.config.SignalFerryProperties;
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
     * <p>SKIP LOCKED lets several nodes claim at the same time without waiting for each other or getting the same row.
     * A claim hides the delivery until the lease ends; if the node dies, the delivery shows up again by itself.
     */
    private static final String CLAIM = """
            with busy as (
                select * from unnest(:busyIds, :busyCounts) as b(endpoint_id, in_flight)
            ), ready as (
                select e.id, due.oldest, slots.free
                from endpoint e
                left join busy b on b.endpoint_id = e.id
                -- a failing endpoint gets a single trial request, not the full number
                cross join lateral (
                    select case when e.consecutive_failures >= :failureThreshold then 1 else :perEndpoint end
                           - coalesce(b.in_flight, 0) as free) slots
                cross join lateral (
                    select min(d.next_attempt_at) as oldest from delivery d
                    where d.endpoint_id = e.id and d.status = 'PENDING' and d.next_attempt_at <= now()) due
                where e.status = 'ACTIVE'
                  and (e.circuit_open_until is null or e.circuit_open_until <= now())
                  and slots.free > 0
                  and due.oldest is not null
                order by due.oldest
                limit :batch
            ), picked as materialized (
                select d.id
                from ready r
                cross join lateral (
                    select id from delivery
                    where endpoint_id = r.id and status = 'PENDING' and next_attempt_at <= now()
                    order by next_attempt_at
                    limit r.free
                    for update skip locked) d
                limit :batch
            ), claimed as (
                update delivery d
                set lease_id = :leaseId,
                    next_attempt_at = now() + :leaseMs * interval '1 millisecond',
                    attempt_count = d.attempt_count + 1,
                    round_attempts = d.round_attempts + 1
                from picked where d.id = picked.id
                returning d.id, d.message_id, d.endpoint_id, d.attempt_count, d.round_attempts
            )
            select c.*, m.body, e.url,
                   array(select s.ciphertext from endpoint_secret s
                         where s.endpoint_id = c.endpoint_id and (s.expires_at is null or s.expires_at > now())
                         order by s.created_at desc) as secrets
            from claimed c
            join message m on m.id = c.message_id
            join endpoint e on e.id = c.endpoint_id""";

    private final JdbcClient jdbc;
    private final SignalFerryProperties.Dispatcher dispatcher;
    private final SignalFerryProperties.Circuit circuit;

    DeliveryQueue(JdbcClient jdbc, SignalFerryProperties properties) {
        this.jdbc = jdbc;
        this.dispatcher = properties.dispatcher();
        this.circuit = properties.circuit();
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
                .param("batch", limit)
                .param("leaseId", leaseId)
                .param("leaseMs", dispatcher.lease().toMillis())
                .query((rs, row) -> new ClaimedDelivery(rs.getObject("id", UUID.class), leaseId,
                        rs.getObject("message_id", UUID.class), rs.getObject("endpoint_id", UUID.class),
                        rs.getString("url"), rs.getString("body"), secrets(rs),
                        rs.getInt("attempt_count"), rs.getInt("round_attempts")))
                .list();
    }

    private static List<byte[]> secrets(ResultSet rs) throws SQLException {
        Array array = rs.getArray("secrets");
        return List.of((byte[][]) array.getArray());
    }

    /**
     * Saves the result of an attempt and decides what happens next.
     *
     * @param retryIn null if there is no next attempt
     * @param pause   break requested by the receiver, applied to the whole endpoint
     * @return false if the lease was lost: another node owns the delivery now, so this result is dropped
     */
    @Transactional
    public boolean complete(ClaimedDelivery delivery, AttemptResult result, @Nullable Duration retryIn, Duration pause) {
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
        return true;
    }

    private void updateHealth(UUID endpointId, AttemptResult result, Duration pause) {
        if (result.outcome() == Outcome.INTERNAL_ERROR) {
            return;
        }
        if (result.delivered()) {
            // the condition skips the write for healthy endpoints, which is nearly always the case
            jdbc.sql("""
                            update endpoint
                            set consecutive_failures = 0, failing_since = null, circuit_open_until = null
                            where id = :id and consecutive_failures > 0""").param("id", endpointId).update();
            return;
        }
        if (result.gone()) {
            jdbc.sql("""
                            update endpoint set status = 'DISABLED', updated_at = now(),
                                                status_reason = 'the receiver answered 410 Gone'
                            where id = :id and status = 'ACTIVE'""").param("id", endpointId).update();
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
        jdbc.sql("""
                        update endpoint
                        set status = 'DISABLED', updated_at = now(), status_reason = 'the receiver has been failing for too long'
                        where id = :id and status = 'ACTIVE'
                          and failing_since <= now() - :disableAfterMs * interval '1 millisecond'""")
                .param("disableAfterMs", circuit.disableAfter().toMillis()).param("id", endpointId).update();
    }

    /** @param oldestAgeSeconds how long the oldest due delivery has been waiting: the best single sign of trouble */
    record Backlog(long due, double oldestAgeSeconds) {
    }

    Backlog backlog() {
        return jdbc.sql("""
                        select count(*) as due,
                               coalesce(extract(epoch from now() - min(d.next_attempt_at)), 0) as oldest_age
                        from delivery d join endpoint e on e.id = d.endpoint_id
                        where d.status = 'PENDING' and d.next_attempt_at <= now() and e.status = 'ACTIVE'
                          and (e.circuit_open_until is null or e.circuit_open_until <= now())""")
                .query((rs, row) -> new Backlog(rs.getLong("due"), rs.getDouble("oldest_age"))).single();
    }
}
