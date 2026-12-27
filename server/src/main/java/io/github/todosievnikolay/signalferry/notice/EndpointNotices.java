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
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionStatus;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ArrayNode;
import tools.jackson.databind.node.ObjectNode;

/**
 * Tells a tenant that endpoints keep failing, were switched off, or work again. Customers often share a provider, and then
 * many endpoints break together. So the news is collected for some minutes, and one notice names all endpoints it is about.
 *
 * <p>The column {@code news} of an endpoint is what has happened to it, written in the transaction where it happens, and
 * {@code noticed} is what the team was told last. News that is not true any more when its time comes is not told: an endpoint
 * that was switched off, activated by somebody and works again has never been a problem for the team.
 */
@Component
public class EndpointNotices {

    /** More of them become several notices, because receivers do not take a body of any size. */
    private static final int MAX_ENDPOINTS = 100;
    private static final int MAX_LINES = 10;
    /** Discord refuses a text of more than 2000 characters, and the template adds the link. */
    private static final int MAX_LIST = 1200;
    private static final int MAX_NAME = 60;
    private static final DateTimeFormatter TIME =
            DateTimeFormatter.ofPattern("d MMMM, HH:mm 'UTC'", Locale.ENGLISH).withZone(ZoneOffset.UTC);

    /**
     * What there is to say about the endpoint e, or null. One that somebody has activated again is news when it fails for as
     * long as before.
     */
    private static final String NEWS = """
            case when e.status = 'DISABLED' and e.news = 'DISABLED' then 'ENDPOINT_DISABLED'
                 when e.status = 'ACTIVE' and e.failing_since <= now() - :afterMs * interval '1 millisecond'
                      and (e.noticed is distinct from 'FAILING' or e.news is not null) then 'ENDPOINT_FAILING'
                 when e.news = 'RECOVERED' then 'ENDPOINT_RECOVERED' end""";
    /** News waits until the team has an endpoint for it, which is some time after it has turned notices on. */
    private static final String MAY_BE_TOLD = """
            n.notices and (n.noticed_at is null or n.noticed_at <= now() - :pauseMs * interval '1 millisecond')
            and exists (select 1 from endpoint z where z.consumer_id = n.id and z.status = 'ACTIVE')""";

    private final JdbcClient jdbc;
    private final TransactionTemplate transactions;
    private final MessageService messages;
    private final DashboardProperties dashboard;
    private final JsonMapper json;
    private final Duration after;
    private final Duration pause;
    private final Duration disableAfter;

    EndpointNotices(JdbcClient jdbc, TransactionTemplate transactions, MessageService messages, DashboardProperties dashboard,
            JsonMapper json, SignalFerryProperties properties) {
        this.jdbc = jdbc;
        this.transactions = transactions;
        this.messages = messages;
        this.dashboard = dashboard;
        this.json = json;
        this.after = properties.warnings().after();
        this.pause = properties.notices().pause();
        this.disableAfter = properties.circuit().disableAfter();
    }

    /** @param id the consumer that gets the notices */
    private record Team(UUID id, UUID tenantId) {
    }

    private record Subject(NoticeType type, UUID id, String consumer, String consumerName, String url, @Nullable String reason,
            @Nullable Instant failingSince) {

        static Subject read(ResultSet rs, int row) throws SQLException {
            OffsetDateTime since = rs.getObject("failing_since", OffsetDateTime.class);
            return new Subject(NoticeType.valueOf(rs.getString("type")), rs.getObject("id", UUID.class), rs.getString("key"),
                    rs.getString("name"), rs.getString("url"), rs.getString("status_reason"), since == null ? null : since.toInstant());
        }

        String customer() {
            String name = Mails.oneLine(consumerName, MAX_NAME);
            return name.isEmpty() || name.equals(consumer) ? consumer : name + " (" + consumer + ")";
        }

        /**
         * For people. The rest of the URL is left out: it can be as secret as a password, and many people read a channel. It
         * would also be too long for Discord.
         */
        String host() {
            URI address = URI.create(url);
            return address.getHost() + (address.getPort() < 0 ? "" : ":" + address.getPort());
        }

        Instant since() {
            return Objects.requireNonNull(failingSince);
        }
    }

    @Scheduled(fixedDelayString = "${signalferry.notices.every}")
    void send() {
        jdbc.sql("select n.id, n.tenant_id from consumer n where " + MAY_BE_TOLD
                        + " and exists (select 1 from endpoint e where e.tenant_id = n.tenant_id and " + NEWS + " is not null)")
                .param("pauseMs", pause.toMillis()).param("afterMs", after.toMillis())
                .query(Team.class).list()
                .forEach(team -> transactions.executeWithoutResult(status -> tell(team, status)));
    }

    private void tell(Team team, TransactionStatus transaction) {
        // the row lock and the condition let only one node go on
        int mine = jdbc.sql("update consumer n set noticed_at = now() where n.id = :id and " + MAY_BE_TOLD)
                .param("id", team.id()).param("pauseMs", pause.toMillis()).update();
        // an endpoint that a delivery is changing at this moment waits for the next notice, so nobody waits for anybody here
        List<Subject> news = mine == 0 ? List.of() : jdbc.sql("""
                        update endpoint e
                        set news = null, noticed = case x.type when 'ENDPOINT_FAILING' then 'FAILING' when 'ENDPOINT_DISABLED' then 'DISABLED' end
                        from (select e.id, %1$s as type from endpoint e
                              where e.tenant_id = :tenantId and %1$s is not null for no key update skip locked) x, consumer c
                        where e.id = x.id and c.id = e.consumer_id
                        returning x.type, e.id, c.key, c.name, e.url, e.status_reason, e.failing_since""".formatted(NEWS))
                .param("tenantId", team.tenantId()).param("afterMs", after.toMillis())
                .query(Subject::read).list();
        if (news.isEmpty()) {
            // the next news should not have to wait for this
            transaction.setRollbackOnly();
            return;
        }
        for (NoticeType type : List.of(NoticeType.ENDPOINT_FAILING, NoticeType.ENDPOINT_DISABLED, NoticeType.ENDPOINT_RECOVERED)) {
            List<Subject> subjects = news.stream().filter(subject -> subject.type() == type)
                    .sorted(Comparator.comparing(Subject::failingSince, Comparator.nullsLast(Comparator.naturalOrder()))
                            .thenComparing(Subject::consumer)).toList();
            for (int from = 0; from < subjects.size(); from += MAX_ENDPOINTS) {
                List<Subject> some = subjects.subList(from, Math.min(from + MAX_ENDPOINTS, subjects.size()));
                messages.sendNotice(team.tenantId(), team.id(), type, data(type, some));
            }
        }
    }

    private ObjectNode data(NoticeType type, List<Subject> subjects) {
        Subject first = subjects.getFirst();
        ObjectNode data = json.createObjectNode();
        data.put("text", subjects.size() == 1 ? text(type, first) : text(type, subjects));
        data.put("link", dashboard.link(subjects.size() > 1 ? "/app/problems"
                : "/app/consumers/" + first.consumer() + "/endpoints/" + first.id()));
        ArrayNode endpoints = data.putArray("endpoints");
        for (Subject subject : subjects) {
            ObjectNode endpoint = endpoints.addObject().put("consumer", subject.consumer())
                    .put("endpointId", subject.id().toString()).put("url", subject.url());
            if (type == NoticeType.ENDPOINT_FAILING) {
                endpoint.put("failingSince", subject.since().toString()).put("disabledAfter", subject.since().plus(disableAfter).toString());
            } else if (type == NoticeType.ENDPOINT_DISABLED) {
                endpoint.put("reason", subject.reason());
            }
        }
        return data;
    }

    private String text(NoticeType type, Subject subject) {
        return "The endpoint of " + subject.customer() + " at " + subject.host() + switch (type) {
            case ENDPOINT_FAILING -> " keeps failing. If nothing changes, it is switched off after " + switchedOffAfter(subject) + ".";
            case ENDPOINT_DISABLED -> " was switched off because " + subject.reason()
                    + ". New events are not kept for it until somebody activates it again.";
            default -> " works again.";
        };
    }

    /** @param subjects the one that fails for the longest time comes first */
    private String text(NoticeType type, List<Subject> subjects) {
        // a provider that they share is most likely the reason
        boolean sameHost = subjects.stream().map(Subject::host).distinct().count() == 1;
        String heading = subjects.size() + " endpoints" + (sameHost ? " at " + subjects.getFirst().host() : "") + switch (type) {
            case ENDPOINT_FAILING -> " keep failing. If nothing changes, the first of them is switched off after "
                    + switchedOffAfter(subjects.getFirst()) + ".";
            case ENDPOINT_DISABLED -> " were switched off. New events are not kept for them until somebody activates them again.";
            default -> " work again.";
        };
        Map<String, Integer> lines = new LinkedHashMap<>();
        for (Subject subject : subjects) {
            lines.merge(subject.customer() + (sameHost ? "" : " at " + subject.host())
                    + (type == NoticeType.ENDPOINT_DISABLED ? ": " + subject.reason() : ""), 1, Integer::sum);
        }
        StringBuilder list = new StringBuilder();
        int named = 0;
        int written = 0;
        for (Map.Entry<String, Integer> line : lines.entrySet()) {
            String next = "\n- " + line.getKey() + (line.getValue() > 1 ? " (" + line.getValue() + " endpoints)" : "");
            if (written == MAX_LINES || list.length() + next.length() > MAX_LIST) {
                break;
            }
            list.append(next);
            written++;
            named += line.getValue();
        }
        return heading + list + (named < subjects.size() ? "\nand " + (subjects.size() - named) + " more" : "");
    }

    private String switchedOffAfter(Subject subject) {
        return TIME.format(subject.since().plus(disableAfter));
    }
}
