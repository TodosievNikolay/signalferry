package io.github.todosievnikolay.signalferry.message;

import io.github.todosievnikolay.signalferry.tenant.TenantLimits;
import io.github.todosievnikolay.signalferry.web.TooManyRequestsException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;

/**
 * Limits how many messages a tenant sends per second, for all nodes together.
 *
 * <p>The database holds a bucket of tokens for every tenant, and every message costs one. Taking them one by one would
 * make all messages of a tenant wait for the same row, so a node takes a portion for a tenth of a second at once and
 * uses it up from memory.
 */
@Component
class MessageAllowance {

    private static final int PORTIONS_PER_SECOND = 10;
    /** After a refusal the node does not ask the database again for a moment, however many requests come in. */
    private static final Duration BREAK = Duration.ofSeconds(1).dividedBy(PORTIONS_PER_SECOND);

    private static final class Portion {

        private int left;
        private long askAgainAt = System.nanoTime();
    }

    private final JdbcClient jdbc;
    private final Counter refused;
    private final ConcurrentMap<UUID, Portion> portions = new ConcurrentHashMap<>();

    MessageAllowance(JdbcClient jdbc, MeterRegistry metrics) {
        this.jdbc = jdbc;
        this.refused = Counter.builder("signalferry.messages.refused")
                .description("messages over the limit of their tenant").register(metrics);
    }

    /** Must be called outside a transaction: the tokens are gone even if the message is not stored. */
    void take(UUID tenantId, TenantLimits limits) {
        Portion portion = portions.computeIfAbsent(tenantId, id -> new Portion());
        synchronized (portion) {
            if (portion.left == 0 && System.nanoTime() - portion.askAgainAt >= 0) {
                portion.left = fetch(tenantId, limits);
                portion.askAgainAt = System.nanoTime() + (portion.left == 0 ? BREAK.toNanos() : 0);
            }
            if (portion.left > 0) {
                portion.left--;
                return;
            }
        }
        refused.increment();
        int perSecond = limits.messagesPerSecond();
        throw new TooManyRequestsException("the limit is " + perSecond + (perSecond == 1 ? " message" : " messages")
                + " per second; wait a second and send this message again");
    }

    /** @return how many tokens this node got, 0 if there are none */
    private int fetch(UUID tenantId, TenantLimits limits) {
        String available = "least(:capacity, %s.tokens + :perSecond"
                + " * greatest(extract(epoch from now() - %1$s.refilled_at), 0)::float8)";
        return jdbc.sql("""
                        insert into message_allowance as mine (tenant_id, tokens, refilled_at)
                        values (:tenantId, :capacity - :portion, now())
                        on conflict (tenant_id) do update set
                            tokens = %1$s - least(floor(%1$s), :portion),
                            refilled_at = greatest(mine.refilled_at, now())
                        returning round(coalesce(%2$s, :capacity) - new.tokens)::int"""
                        .formatted(available.formatted("mine"), available.formatted("old")))
                .param("tenantId", tenantId).param("perSecond", (double) limits.messagesPerSecond())
                .param("capacity", (double) limits.burst())
                .param("portion", (double) Math.max(1, limits.messagesPerSecond() / PORTIONS_PER_SECOND))
                .query(Integer.class).single();
    }
}
