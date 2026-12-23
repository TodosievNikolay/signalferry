package io.github.todosievnikolay.signalferry.endpoint;

import io.github.todosievnikolay.signalferry.account.AccountService;
import io.github.todosievnikolay.signalferry.account.DashboardProperties;
import io.github.todosievnikolay.signalferry.config.SignalFerryProperties;
import io.github.todosievnikolay.signalferry.mail.Mails;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.function.Function;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Tells a team by email that an endpoint keeps failing or was switched off. New events are not kept for an endpoint
 * that is switched off, so somebody has to know.
 *
 * <p>Every endpoint is reported once per outage, and all news of a tenant go into one email: if a thousand customers of
 * a tenant share a broken provider, its team must not get a thousand emails.
 */
@Component
class EndpointWarnings {

    private static final int MAX_LISTED = 20;
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("d MMMM, HH:mm 'UTC'", Locale.ENGLISH).withZone(ZoneOffset.UTC);

    /** Switched off by us and not by a person, or failing for long enough. */
    private static final String NEWS = """
            (e.status = 'DISABLED' and e.status_reason is not null and e.reported is distinct from 'DISABLED'
             or e.status = 'ACTIVE' and e.reported is null and e.failing_since <= now() - :afterMs * interval '1 millisecond')""";
    private static final String MAY_BE_WARNED =
            "(t.warned_at is null or t.warned_at <= now() - :pauseMs * interval '1 millisecond')";

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final Mails mails;
    private final AccountService accounts;
    private final DashboardProperties dashboard;
    private final SignalFerryProperties.Warnings settings;
    private final Duration disableAfter;

    EndpointWarnings(JdbcClient jdbc, TransactionTemplate transactions, Mails mails, AccountService accounts,
            DashboardProperties dashboard, SignalFerryProperties properties) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.mails = mails;
        this.accounts = accounts;
        this.dashboard = dashboard;
        this.settings = properties.warnings();
        this.disableAfter = properties.circuit().disableAfter();
    }

    private record Trouble(UUID id, String consumer, String url, boolean disabled, @Nullable String reason,
            @Nullable Instant failingSince) {
    }

    @Scheduled(fixedDelayString = "${signalferry.warnings.every}")
    void send() {
        if (!mails.enabled()) {
            return;
        }
        // Tenants where nobody can get emails are left out, so they hear about it as soon as somebody can.
        List<UUID> tenants = jdbc.sql("""
                        select t.id from tenant t
                        where exists (select 1 from endpoint e where e.tenant_id = t.id and %s) and %s
                          and exists (select 1 from member m where m.tenant_id = t.id and m.wants_warnings
                                                               and m.email_confirmed_at is not null)
                        """.formatted(NEWS, MAY_BE_WARNED))
                .param("afterMs", settings.after().toMillis()).param("pauseMs", settings.pause().toMillis())
                .query(UUID.class).list();
        for (UUID tenant : tenants) {
            transactions.executeWithoutResult(status -> warn(tenant, status));
        }
    }

    private void warn(UUID tenantId, TransactionStatus transaction) {
        // the row lock and the condition let only one node go on
        String company = jdbc.sql("update tenant t set warned_at = now() where t.id = :id and " + MAY_BE_WARNED + " returning t.name")
                .param("id", tenantId).param("pauseMs", settings.pause().toMillis())
                .query(String.class).optional().orElse(null);
        if (company == null) {
            return;
        }
        List<Trouble> news = jdbc.sql("""
                        update endpoint e set reported = case e.status when 'DISABLED' then 'DISABLED' else 'FAILING' end
                        from consumer c
                        where c.id = e.consumer_id and e.tenant_id = :id and %s
                        returning e.id, c.key, e.url, e.status, e.status_reason, e.failing_since""".formatted(NEWS))
                .param("id", tenantId).param("afterMs", settings.after().toMillis())
                .query((rs, row) -> {
                    OffsetDateTime since = rs.getObject("failing_since", OffsetDateTime.class);
                    return new Trouble(rs.getObject("id", UUID.class), rs.getString("key"), rs.getString("url"),
                            rs.getString("status").equals("DISABLED"), rs.getString("status_reason"),
                            since == null ? null : since.toInstant());
                }).list();
        List<String> recipients = accounts.warningRecipients(tenantId);
        if (news.isEmpty() || recipients.isEmpty()) {
            // it recovered, or the last recipient left, since the first query
            transaction.setRollbackOnly();
            return;
        }
        List<Trouble> disabled = news.stream().filter(Trouble::disabled).toList();
        List<Trouble> failing = news.stream().filter(trouble -> !trouble.disabled()).toList();
        String subject = disabled.isEmpty() ? endpoints(failing.size(), "keeps failing", "keep failing")
                : endpoints(disabled.size(), "was switched off", "were switched off");
        String text = text(Mails.oneLine(company, 60), disabled, failing);
        recipients.forEach(recipient -> mails.send(recipient, subject, text, Duration.ofDays(1)));
    }

    private String text(String company, List<Trouble> disabled, List<Trouble> failing) {
        StringBuilder text = new StringBuilder("Hello,\n\nthere is news about the endpoints of ").append(company).append(".\n");
        if (!disabled.isEmpty()) {
            text.append("\nSWITCHED OFF. New events are not kept for them until somebody activates them again.\n")
                    .append(list(disabled, trouble -> "Reason: " + trouble.reason()));
        }
        if (!failing.isEmpty()) {
            text.append("\nFAILING. SignalFerry keeps trying, but if nothing changes, they are switched off too.\n")
                    .append(list(failing, trouble -> "Failing since " + TIME.format(trouble.failingSince())
                            + ", switched off after " + TIME.format(trouble.failingSince().plus(disableAfter))));
        }
        return text.append("\nYou can stop these emails in your account: ").append(dashboard.link("/app/account")).append('\n')
                .toString();
    }

    private String list(List<Trouble> troubles, Function<Trouble, String> detail) {
        StringBuilder list = new StringBuilder();
        for (Trouble trouble : troubles.subList(0, Math.min(troubles.size(), MAX_LISTED))) {
            list.append("\n  ").append(trouble.url()).append(" (consumer ").append(trouble.consumer()).append(")\n  ")
                    .append(detail.apply(trouble)).append("\n  ")
                    .append(dashboard.link("/app/consumers/" + trouble.consumer() + "/endpoints/" + trouble.id())).append('\n');
        }
        if (troubles.size() > MAX_LISTED) {
            list.append("\n  And ").append(troubles.size() - MAX_LISTED).append(" more, see ")
                    .append(dashboard.link("/app/consumers")).append('\n');
        }
        return list.toString();
    }

    private static String endpoints(int count, String one, String many) {
        return count == 1 ? "An endpoint " + one : count + " endpoints " + many;
    }
}
