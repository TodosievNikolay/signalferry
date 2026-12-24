package io.github.todosievnikolay.signalferry.message;

import java.util.List;
import java.util.UUID;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Deliveries with the same ordering key for the same endpoint stand in a line: the next one is sent when the one before
 * is finished.
 *
 * <p>Only the first delivery in a line may be sent. The others are {@code blocked}, and the queue does not see them. Whoever
 * finishes the first one calls the next in the same transaction. That is safe only while nobody joins the line at the same
 * moment: a new delivery could still see the old one unfinished and wait for it forever. So everybody who changes a line
 * locks it first.
 */
@Component
public class DeliveryLines {

    /** Lines that are repaired in one transaction. Every one of them needs a lock, and the space for locks is limited. */
    private static final int BATCH = 200;

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final ApplicationEventPublisher events;

    DeliveryLines(JdbcClient jdbc, TransactionTemplate transactions, ApplicationEventPublisher events) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.events = events;
    }

    public record Line(UUID consumerId, UUID endpointId, String orderingKey) {
    }

    /** Locks the lines of this key at all endpoints of the consumer until the transaction ends. */
    void lock(UUID consumerId, String orderingKey) {
        lockKeys(new SqlArrayValue("uuid", consumerId), new SqlArrayValue("text", orderingKey));
    }

    /**
     * Also keeps the endpoints from being deleted. That would lock the same deliveries in another order, and the two
     * transactions could wait for each other.
     */
    public void lock(List<Line> lines) {
        lockKeys(uuids(lines, Line::consumerId), keys(lines));
        jdbc.sql("select id from endpoint where id = any(:ids) order by id for key share")
                .param("ids", uuids(lines, Line::endpointId)).query(UUID.class).list();
    }

    /** Always in the same order, so two transactions with several lines cannot wait for each other. */
    private void lockKeys(SqlArrayValue consumerIds, SqlArrayValue orderingKeys) {
        jdbc.sql("""
                        select pg_advisory_xact_lock(lock) from (
                            select distinct hashtextextended(consumer_id || ' ' || ordering_key, 0) as lock
                            from unnest(:consumerIds, :orderingKeys) as line(consumer_id, ordering_key)
                            order by lock) sorted""")
                .param("consumerIds", consumerIds).param("orderingKeys", orderingKeys)
                .query((rs, row) -> row).list();
    }

    /** The next delivery in each line may be sent, unless another one still may. The lines have to be locked. */
    public int callNext(List<Line> lines) {
        int called = jdbc.sql("""
                        update delivery d set blocked = false, next_attempt_at = now()
                        from unnest(:endpointIds, :orderingKeys) as line(endpoint_id, ordering_key)
                        cross join lateral (
                            select id from delivery
                            where endpoint_id = line.endpoint_id and ordering_key = line.ordering_key and status = 'PENDING'
                            order by turn
                            limit 1) next
                        where d.id = next.id and not exists (
                            select 1 from delivery first
                            where first.endpoint_id = line.endpoint_id and first.ordering_key = line.ordering_key
                              and first.status = 'PENDING' and not first.blocked)""")
                .param("endpointIds", uuids(lines, Line::endpointId)).param("orderingKeys", keys(lines)).update();
        if (called > 0) {
            events.publishEvent(new DeliveriesQueued(called));
        }
        return called;
    }

    /**
     * Calls the next delivery in every line where nobody may be sent: after the first one was deleted, or after many
     * failed ones have joined their lines again.
     *
     * @param endpointId null for all endpoints
     */
    public int repair(@Nullable UUID endpointId) {
        List<Line> stuck = jdbc.sql("""
                        select distinct e.consumer_id, d.endpoint_id, d.ordering_key
                        from delivery d join endpoint e on e.id = d.endpoint_id
                        where d.status = 'PENDING' and d.ordering_key is not null and d.blocked
                          and (:endpointId::uuid is null or d.endpoint_id = :endpointId)
                          and not exists (
                              select 1 from delivery first
                              where first.endpoint_id = d.endpoint_id and first.ordering_key = d.ordering_key
                                and first.status = 'PENDING' and not first.blocked)""")
                .param("endpointId", endpointId)
                .query((rs, row) -> new Line(rs.getObject("consumer_id", UUID.class),
                        rs.getObject("endpoint_id", UUID.class), rs.getString("ordering_key")))
                .list();
        int called = 0;
        for (int from = 0; from < stuck.size(); from += BATCH) {
            List<Line> batch = stuck.subList(from, Math.min(from + BATCH, stuck.size()));
            called += transactions.execute(status -> {
                lock(batch);
                return callNext(batch);
            });
        }
        return called;
    }

    private static SqlArrayValue uuids(List<Line> lines, Function<Line, UUID> id) {
        return new SqlArrayValue("uuid", lines.stream().map(id).toArray());
    }

    private static SqlArrayValue keys(List<Line> lines) {
        return new SqlArrayValue("text", lines.stream().map(Line::orderingKey).toArray());
    }
}
