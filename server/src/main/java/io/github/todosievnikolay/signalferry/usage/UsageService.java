package io.github.todosievnikolay.signalferry.usage;

import io.github.todosievnikolay.signalferry.tenant.LimitService;
import io.github.todosievnikolay.signalferry.tenant.TenantLimits;
import io.github.todosievnikolay.signalferry.web.MonthlyLimitException;
import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import java.time.Duration;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.concurrent.ThreadLocalRandom;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;

/** Counts the messages of every tenant per calendar month, and refuses more than its plan allows. */
@Service
public class UsageService {

    public static final String THIS_MONTH = "date_trunc('month', now() at time zone 'UTC')::date";
    private static final int SLOTS = 16;
    private static final Duration KNOWN_FOR = Duration.ofSeconds(1);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMMM yyyy", Locale.ENGLISH);

    /** What this node believes: the number in the database when it last looked, and what it has added since. */
    private static final class Known {

        private long messages;
        private long readAgainAt = System.nanoTime();
    }

    private final JdbcClient jdbc;
    private final LimitService limits;
    private final Counter refused;
    private final ConcurrentMap<UUID, Known> known = new ConcurrentHashMap<>();

    UsageService(JdbcClient jdbc, LimitService limits, MeterRegistry metrics) {
        this.jdbc = jdbc;
        this.limits = limits;
        this.refused = Counter.builder("signalferry.messages.used.up")
                .description("messages refused because those of the month are used up").register(metrics);
    }

    /**
     * Counts one message in the transaction that stores it, so the number is right whatever happens. Call it last: until
     * the end of the transaction, other messages in the same slot wait.
     */
    public void count(UUID tenantId, TenantLimits limits) {
        Long limit = limits.messagesPerMonth();
        if (limit != null && !limits.softLimit()) {
            refuseIfUsedUp(tenantId, limit);
        }
        jdbc.sql("insert into message_count as mine (tenant_id, month, slot, messages) values (:tenantId, " + THIS_MONTH + """
                        , :slot, 1)
                        on conflict (tenant_id, month, slot) do update set messages = mine.messages + 1""")
                .param("tenantId", tenantId).param("slot", ThreadLocalRandom.current().nextInt(SLOTS)).update();
    }

    /** Adding up the slots for every message would cost too much, so a few more than allowed can get through. */
    private void refuseIfUsedUp(UUID tenantId, long limit) {
        Known mine = known.computeIfAbsent(tenantId, id -> new Known());
        synchronized (mine) {
            if (System.nanoTime() - mine.readAgainAt >= 0) {
                mine.messages = thisMonth(tenantId).messages();
                mine.readAgainAt = System.nanoTime() + KNOWN_FOR.toNanos();
            }
            if (mine.messages < limit) {
                mine.messages++;
                return;
            }
        }
        refused.increment();
        LocalDate next = thisMonth(tenantId).start().plusMonths(1);
        throw new MonthlyLimitException(String.format(Locale.ENGLISH, "the %,d messages of this month are used up; ", limit)
                + (limits.plans().isEmpty() ? "" : "a larger plan helps at once, otherwise ")
                + "new messages are accepted again from " + DAY.format(next) + " (UTC)");
    }

    public record Month(LocalDate start, long messages) {
    }

    private Month thisMonth(UUID tenantId) {
        return jdbc.sql("select " + THIS_MONTH + " as start, coalesce(sum(messages), 0)::bigint as messages"
                        + " from message_count where tenant_id = :tenantId and month = " + THIS_MONTH)
                .param("tenantId", tenantId).query(Month.class).single();
    }

    public Usage of(UUID tenantId) {
        Month month = thisMonth(tenantId);
        TenantLimits allowed = limits.of(tenantId);
        return new Usage(month.start(), month.start().plusMonths(1), month.messages(), allowed.messagesPerMonth(),
                allowed.softLimit(), allowed.plan());
    }

    /** The months before this one, the latest first. Months without messages are missing. */
    public List<Month> before(UUID tenantId, int count) {
        return jdbc.sql("select month as start, sum(messages)::bigint as messages from message_count"
                        + " where tenant_id = :tenantId and month < " + THIS_MONTH
                        + " group by month order by month desc limit :count")
                .param("tenantId", tenantId).param("count", count).query(Month.class).list();
    }
}
