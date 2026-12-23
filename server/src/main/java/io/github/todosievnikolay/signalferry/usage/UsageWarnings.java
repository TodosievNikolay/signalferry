package io.github.todosievnikolay.signalferry.usage;

import io.github.todosievnikolay.signalferry.account.AccountService;
import io.github.todosievnikolay.signalferry.account.DashboardProperties;
import io.github.todosievnikolay.signalferry.mail.Mails;
import java.time.Duration;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Tells the owners of a team by email when most of the messages of the month are used up, and again when all of them
 * are. They cannot switch this off: it is at most two emails a month, and afterwards their events may be refused.
 */
@Component
class UsageWarnings {

    private static final DateTimeFormatter MONTH = DateTimeFormatter.ofPattern("MMMM", Locale.ENGLISH);
    private static final DateTimeFormatter DAY = DateTimeFormatter.ofPattern("d MMMM", Locale.ENGLISH);

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final UsageService usage;
    private final Mails mails;
    private final AccountService accounts;
    private final DashboardProperties dashboard;

    UsageWarnings(JdbcClient jdbc, TransactionTemplate transactions, UsageService usage, Mails mails,
            AccountService accounts, DashboardProperties dashboard) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.usage = usage;
        this.mails = mails;
        this.accounts = accounts;
        this.dashboard = dashboard;
    }

    private record Tenant(UUID id, String name) {
    }

    @Scheduled(fixedDelayString = "${signalferry.warnings.every}")
    void send() {
        if (!mails.enabled()) {
            return;
        }
        // Tenants where nobody can get emails are left out, so they hear about it as soon as somebody can.
        List<Tenant> tenants = jdbc.sql("select t.id, t.name from tenant t where exists (select 1 from message_count c"
                        + " where c.tenant_id = t.id and c.month = " + UsageService.THIS_MONTH + """
                        ) and exists (select 1 from member m where m.tenant_id = t.id and m.role = 'OWNER'
                                                               and m.email_confirmed_at is not null)""")
                .query(Tenant.class).list();
        for (Tenant tenant : tenants) {
            Usage current = usage.of(tenant.id());
            if (current.usedUp() || current.almostUsedUp()) {
                transactions.executeWithoutResult(status -> warn(tenant, current));
            }
        }
    }

    private void warn(Tenant tenant, Usage current) {
        // only one node can insert the row
        int inserted = jdbc.sql("""
                        insert into usage_warning (tenant_id, month, monthly_limit, percent)
                        values (:id, :month, :limit, :percent) on conflict do nothing""")
                .param("id", tenant.id()).param("month", current.from()).param("limit", current.messagesPerMonth())
                .param("percent", current.usedUp() ? 100 : Usage.WARN_AT_PERCENT).update();
        if (inserted == 0) {
            return;
        }
        String month = MONTH.format(current.from());
        String subject = current.usedUp() ? "The messages of " + month + " are used up"
                : current.percent() + "% of the messages of " + month + " are used up";
        String text = text(Mails.oneLine(tenant.name(), 60), month, current);
        accounts.ownerAddresses(tenant.id()).forEach(owner -> mails.send(owner, subject, text, Duration.ofDays(1)));
    }

    private String text(String company, String month, Usage current) {
        String next = DAY.format(current.until()) + " (UTC)";
        String consequence;
        if (current.softLimit()) {
            consequence = "Nothing is refused: SignalFerry accepts more messages than that.";
        } else if (current.usedUp()) {
            consequence = "SIGNALFERRY REFUSES NEW MESSAGES until " + next + ". What was accepted before is still delivered.";
        } else {
            consequence = "When all of them are used up, SignalFerry refuses new messages until " + next + ".";
        }
        return String.format(Locale.ENGLISH, "Hello,\n\n%s has sent %,d messages in %s. %s are included.\n\n%s\n\nYour usage%s: %s\n",
                company, current.messages(), month, String.format(Locale.ENGLISH, "%,d", current.messagesPerMonth()), consequence,
                current.plan() == null ? "" : " and the plans", dashboard.link("/app/usage"));
    }
}
