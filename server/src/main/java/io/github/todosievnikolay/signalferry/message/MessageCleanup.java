package io.github.todosievnikolay.signalferry.message;

import io.github.todosievnikolay.signalferry.config.SignalFerryProperties;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataAccessException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Deletes messages that are older than the retention of their tenant, together with deliveries and attempts.
 *
 * <p>It works in small batches: a single large DELETE would hold its locks for minutes and lose everything if it fails.
 */
@Component
class MessageCleanup {

    private static final Logger log = LoggerFactory.getLogger(MessageCleanup.class);

    /** The key of the lock that lets one node work at a time. Any number that nothing else in this database uses. */
    private static final long LOCK = 5_309_113_772_801L;
    private static final String LOCK_TIMEOUT = "55P03";
    private static final String DEADLOCK = "40P01";

    /**
     * Looks into every consumer, because there the index leads directly to the oldest message. Ids contain the time, so
     * they can be compared with an id made for the oldest moment that is kept.
     */
    private static final String FIND = """
            with oldest_kept as materialized (
                select t.id as tenant_id,
                       uuidv7(make_interval(days => -coalesce(t.retention_days, p.days, :defaultDays))) as message_id
                from tenant t
                left join unnest(:plans, :planDays) as p(plan, days) on p.plan = coalesce(t.plan, :firstPlan::text)
            )
            select c.id as consumer_id, old.id as message_id
            from consumer c
            join oldest_kept k on k.tenant_id = c.tenant_id
            cross join lateral (
                select m.id from message m
                where m.consumer_id = c.id and m.id < k.message_id and not exists (
                    select 1 from delivery d join endpoint e on e.id = d.endpoint_id
                    where d.message_id = m.id and d.status = 'PENDING' and not d.blocked and e.status = 'ACTIVE')
                order by m.id
                limit :batch
                for update skip locked) old
            where c.id >= :from
            order by c.id
            limit :batch""";

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final DeliveryLines lines;
    private final int defaultDays;
    private final List<SignalFerryProperties.Plan> plans;
    private final int batchSize;
    private final Counter deleted;

    MessageCleanup(JdbcClient jdbc, TransactionTemplate transactions, DeliveryLines lines,
            SignalFerryProperties properties, MeterRegistry metrics) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.lines = lines;
        this.defaultDays = properties.limits().retentionDays();
        this.plans = properties.plans();
        this.batchSize = properties.cleanUp().batchSize();
        this.deleted = Counter.builder("signalferry.messages.deleted")
                .description("messages older than the retention of their tenant").register(metrics);
    }

    private record Old(UUID consumerId, UUID messageId) {
    }

    /** @param next the consumer to continue with, or null if there is nothing left */
    private record Batch(int deleted, UUID next) {
    }

    @Scheduled(fixedDelayString = "${signalferry.clean-up.every}")
    void cleanUp() {
        long start = System.nanoTime();
        int total = 0;
        UUID from = new UUID(0, 0);
        try {
            while (from != null && !Thread.currentThread().isInterrupted()) {
                UUID consumer = from;
                Batch batch = transactions.execute(status -> deleteBatch(consumer));
                total += batch.deleted();
                from = batch.next();
            }
        } catch (DataAccessException e) {
            if (!isLockConflict(e)) {
                throw e;
            }
            log.info("The clean-up made way for something else and continues with the next run");
        }
        if (total > 0) {
            deleted.increment(total);
            log.info("Deleted {} old messages in {}", total, Duration.ofNanos(System.nanoTime() - start));
        }
        // the first delivery in a line may have been among them
        lines.repair(null);
    }

    /** Spring has no exception of its own for a lock timeout of PostgreSQL. */
    private static boolean isLockConflict(DataAccessException e) {
        return e.getMostSpecificCause() instanceof SQLException cause
                && (LOCK_TIMEOUT.equals(cause.getSQLState()) || DEADLOCK.equals(cause.getSQLState()));
    }

    private Batch deleteBatch(UUID from) {
        if (!jdbc.sql("select pg_try_advisory_xact_lock(:key)").param("key", LOCK).query(Boolean.class).single()) {
            return new Batch(0, null);
        }
        // Shorter than the time after which PostgreSQL looks for deadlocks (1 s): if somebody deletes an endpoint at the
        // same moment, it is always the clean-up that gives way.
        jdbc.sql("set local lock_timeout = '200ms'").update();
        List<Old> old = jdbc.sql(FIND).param("defaultDays", defaultDays).param("batch", batchSize).param("from", from)
                .param("plans", new SqlArrayValue("text", plans.stream().map(SignalFerryProperties.Plan::id).toArray()))
                .param("planDays", new SqlArrayValue("int", plans.stream().map(plan -> plan.limits().retentionDays()).toArray()))
                .param("firstPlan", plans.isEmpty() ? null : plans.getFirst().id())
                .query((rs, row) -> new Old(rs.getObject("consumer_id", UUID.class), rs.getObject("message_id", UUID.class)))
                .list();
        SqlArrayValue ids = new SqlArrayValue("uuid", old.stream().map(Old::messageId).toArray());
        // The state is checked again, because somebody may have replayed a delivery since the first query.
        jdbc.sql("""
                        delete from delivery d using endpoint e
                        where d.message_id = any(:ids) and e.id = d.endpoint_id
                          and not (d.status = 'PENDING' and not d.blocked and e.status = 'ACTIVE')""").param("ids", ids).update();
        int count = jdbc.sql("""
                        delete from message m
                        where m.id = any(:ids) and not exists (select 1 from delivery d where d.message_id = m.id)""")
                .param("ids", ids).update();
        return new Batch(count, old.size() < batchSize ? null : old.getLast().consumerId());
    }
}
