package io.github.todosievnikolay.signalferry.notice;

import io.github.todosievnikolay.signalferry.account.DashboardProperties;
import io.github.todosievnikolay.signalferry.message.MessageService;
import io.github.todosievnikolay.signalferry.message.NoticeType;
import io.github.todosievnikolay.signalferry.usage.Usage;
import io.github.todosievnikolay.signalferry.usage.UsageService;
import java.time.format.DateTimeFormatter;
import java.util.Locale;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

/** Tells a tenant that most of the messages of the month are used up, and again when all of them are. */
@Component
class UsageNotices {

    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMMM", Locale.ENGLISH);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMMM", Locale.ENGLISH);

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final UsageService usage;
    private final MessageService messages;
    private final DashboardProperties dashboard;
    private final JsonMapper json;

    UsageNotices(JdbcClient jdbc, TransactionTemplate transactions, UsageService usage, MessageService messages,
            DashboardProperties dashboard, JsonMapper json) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.usage = usage;
        this.messages = messages;
        this.dashboard = dashboard;
        this.json = json;
    }

    /** @param id the consumer that gets the notice */
    private record Receiver(UUID id, UUID tenantId) {
    }

    @Scheduled(fixedDelayString = "${signalferry.warnings.every}")
    void send() {
        // the news waits until the team has an endpoint for it
        jdbc.sql("""
                        select n.id, n.tenant_id from consumer n
                        where n.notices and exists (select 1 from endpoint e where e.consumer_id = n.id and e.status = 'ACTIVE')
                          and exists (select 1 from message_count c where c.tenant_id = n.tenant_id and c.month =\s"""
                        + UsageService.THIS_MONTH + ")")
                .query(Receiver.class).list().forEach(receiver -> {
                    Usage current = usage.of(receiver.tenantId());
                    if (current.usedUp() || current.almostUsedUp()) {
                        transactions.executeWithoutResult(status -> send(receiver, current));
                    }
                });
    }

    private void send(Receiver receiver, Usage current) {
        // only one node can insert the row
        int inserted = jdbc.sql("""
                        insert into usage_warning (tenant_id, month, monthly_limit, percent, channel)
                        values (:id, :month, :limit, :percent, 'NOTICE') on conflict do nothing""")
                .param("id", receiver.tenantId()).param("month", current.from()).param("limit", current.messagesPerMonth())
                .param("percent", current.usedUp() ? 100 : Usage.WARN_AT_PERCENT).update();
        if (inserted == 0) {
            return;
        }
        messages.sendNotice(receiver.tenantId(), receiver.id(),
                current.usedUp() ? NoticeType.USAGE_USED_UP : NoticeType.USAGE_HIGH,
                json.createObjectNode().put("text", text(current)).put("link", dashboard.link("/app/usage"))
                        .put("messages", current.messages()).put("messagesPerMonth", current.messagesPerMonth())
                        .put("refused", current.usedUp() && !current.softLimit()));
    }

    private static String text(Usage current) {
        String month = MONTH.format(current.from());
        String then = current.softLimit() ? "accepted as well." : "refused until " + DAY.format(current.until()) + " (UTC).";
        return current.usedUp()
                ? String.format(Locale.ENGLISH, "All %,d messages of %s are used up. New ones are %s", current.messagesPerMonth(), month, then)
                : String.format(Locale.ENGLISH, "%d%% of the %,d messages of %s are used up. When all of them are, new ones are %s",
                        current.percent(), current.messagesPerMonth(), month, then);
    }
}
