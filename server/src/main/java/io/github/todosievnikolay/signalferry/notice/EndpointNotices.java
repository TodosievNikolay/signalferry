package io.github.todosievnikolay.signalferry.notice;

import io.github.todosievnikolay.signalferry.account.DashboardProperties;
import io.github.todosievnikolay.signalferry.config.SignalFerryProperties;
import io.github.todosievnikolay.signalferry.mail.Mails;
import io.github.todosievnikolay.signalferry.message.MessageService;
import io.github.todosievnikolay.signalferry.message.NoticeType;
import java.net.URI;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

/**
 * Tells a tenant that an endpoint keeps failing, was switched off, or works again. Programs read this too, so unlike the
 * emails of {@code EndpointWarnings} there is one notice for every endpoint, and it does not wait for others.
 *
 * <p>The column {@code noticed} of the endpoint remembers what was said last. Without a consumer for notices it stays empty:
 * whoever turns them on hears about what happens from then on, and about what is failing at that moment.
 */
@Component
public class EndpointNotices {

    private static final int BATCH = 100;
    private static final int MAX_NAME = 60;
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("d MMMM, HH:mm 'UTC'", Locale.ENGLISH).withZone(ZoneOffset.UTC);

    private static final String COLUMNS =
            " e.tenant_id, n.id as notices_id, e.id, c.key, c.name, e.url, e.status_reason, e.failing_since";
    /** Nothing is found if the tenant does not want notices. */
    private static final String OF_ITS_CONSUMERS =
            " c.id = e.consumer_id and n.tenant_id = e.tenant_id and n.notices ";

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final MessageService messages;
    private final DashboardProperties dashboard;
    private final JsonMapper json;
    private final Duration after;
    private final Duration disableAfter;

    EndpointNotices(JdbcClient jdbc, TransactionTemplate transactions, MessageService messages, DashboardProperties dashboard,
            JsonMapper json, SignalFerryProperties properties) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.messages = messages;
        this.dashboard = dashboard;
        this.json = json;
        this.after = properties.warnings().after();
        this.disableAfter = properties.circuit().disableAfter();
    }

    /** @param noticesId the consumer that gets the notice */
    private record Subject(UUID tenantId, UUID noticesId, UUID id, String consumer, String consumerName, String url,
            @Nullable String reason, @Nullable Instant failingSince) {

        static Subject read(ResultSet rs, int row) throws SQLException {
            OffsetDateTime since = rs.getObject("failing_since", OffsetDateTime.class);
            return new Subject(rs.getObject("tenant_id", UUID.class), rs.getObject("notices_id", UUID.class),
                    rs.getObject("id", UUID.class), rs.getString("key"), rs.getString("name"), rs.getString("url"),
                    rs.getString("status_reason"), since == null ? null : since.toInstant());
        }

        /**
         * For people. The rest of the URL is left out: it can be as secret as a password, and many people read a channel. It
         * would also be too long for Discord.
         */
        String endpoint() {
            URI address = URI.create(url);
            String name = Mails.oneLine(consumerName, MAX_NAME);
            return "The endpoint of " + (name.isEmpty() ? consumer : name + " (" + consumer + ")") + " at " + address.getHost()
                    + (address.getPort() < 0 ? "" : ":" + address.getPort());
        }
    }

    /** Call it in the transaction that switches the endpoint off. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void switchedOff(UUID endpointId) {
        jdbc.sql("update endpoint e set noticed = 'DISABLED' from consumer c, consumer n where e.id = :id and" + OF_ITS_CONSUMERS
                        + "returning" + COLUMNS)
                .param("id", endpointId).query(Subject::read).optional().ifPresent(subject -> {
                    ObjectNode data = data(subject, subject.endpoint() + " was switched off because " + subject.reason()
                            + ". New events are not kept for it until somebody activates it again.");
                    send(subject, NoticeType.ENDPOINT_DISABLED, data.put("reason", subject.reason()));
                });
    }

    /** Call it in the transaction that notes the success, and only if there was another notice before. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void worksAgain(UUID endpointId) {
        jdbc.sql("select" + COLUMNS + " from endpoint e, consumer c, consumer n where e.id = :id and" + OF_ITS_CONSUMERS)
                .param("id", endpointId).query(Subject::read).optional().ifPresent(subject ->
                        send(subject, NoticeType.ENDPOINT_RECOVERED, data(subject, subject.endpoint() + " works again.")));
    }

    @Scheduled(fixedDelayString = "${signalferry.warnings.every}")
    void keepsFailing() {
        // a provider that many customers share can break all their endpoints together
        int found;
        do {
            found = Objects.requireNonNull(transactions.execute(status -> nextFailing()));
        } while (found == BATCH);
    }

    /**
     * An endpoint that somebody has activated again is news when it fails for as long as before. The news waits until the
     * team has an endpoint for it, which is some time after it has turned notices on. SKIP LOCKED is for the other nodes,
     * which do the same at the same time.
     */
    private int nextFailing() {
        List<Subject> failing = jdbc.sql("update endpoint e set noticed = 'FAILING' from consumer c, consumer n where"
                        + OF_ITS_CONSUMERS + """
                        and e.id in (
                            select x.id from endpoint x join consumer y on y.tenant_id = x.tenant_id and y.notices
                            where x.status = 'ACTIVE' and x.noticed is distinct from 'FAILING'
                              and x.failing_since <= now() - :afterMs * interval '1 millisecond'
                              and exists (select 1 from endpoint z where z.consumer_id = y.id and z.status = 'ACTIVE')
                            limit :batch for no key update of x skip locked)
                        returning""" + COLUMNS)
                .param("afterMs", after.toMillis()).param("batch", BATCH).query(Subject::read).list();
        for (Subject subject : failing) {
            Instant since = Objects.requireNonNull(subject.failingSince());
            Instant until = since.plus(disableAfter);
            ObjectNode data = data(subject, subject.endpoint() + " keeps failing. If nothing changes, it is switched off after "
                    + TIME.format(until) + ".");
            send(subject, NoticeType.ENDPOINT_FAILING, data.put("failingSince", since.toString()).put("disabledAfter", until.toString()));
        }
        return failing.size();
    }

    private ObjectNode data(Subject subject, String text) {
        return json.createObjectNode().put("text", text)
                .put("link", dashboard.link("/app/consumers/" + subject.consumer() + "/endpoints/" + subject.id()))
                .put("consumer", subject.consumer()).put("endpointId", subject.id().toString()).put("url", subject.url());
    }

    private void send(Subject subject, NoticeType type, ObjectNode data) {
        messages.sendNotice(subject.tenantId(), subject.noticesId(), type, data);
    }
}
