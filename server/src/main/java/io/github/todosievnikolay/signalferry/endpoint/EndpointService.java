package io.github.todosievnikolay.signalferry.endpoint;

import io.github.todosievnikolay.signalferry.activity.Action;
import io.github.todosievnikolay.signalferry.activity.ActivityLog;
import io.github.todosievnikolay.signalferry.activity.Difference;
import io.github.todosievnikolay.signalferry.config.Ids;
import io.github.todosievnikolay.signalferry.consumer.Consumer;
import io.github.todosievnikolay.signalferry.consumer.ConsumerService;
import io.github.todosievnikolay.signalferry.signature.SigningSecret;
import io.github.todosievnikolay.signalferry.template.BodyTemplate;
import io.github.todosievnikolay.signalferry.tenant.LimitService;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import io.github.todosievnikolay.signalferry.web.Page;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

@Service
public class EndpointService {

    private static final String COLUMNS = """
            e.id, e.url, e.description, e.event_types, e.template, e.status, e.status_reason, e.consecutive_failures,
            e.failing_since, e.circuit_open_until, e.created_at, e.updated_at""";

    private final JdbcClient jdbc;
    private final ConsumerService consumers;
    private final TargetUrlPolicy urlPolicy;
    private final SecretCipher cipher;
    private final LimitService limits;
    private final ActivityLog log;
    private final JsonMapper json;

    EndpointService(JdbcClient jdbc, ConsumerService consumers, TargetUrlPolicy urlPolicy, SecretCipher cipher,
            LimitService limits, JsonMapper json, ActivityLog log) {
        this.jdbc = jdbc;
        this.consumers = consumers;
        this.urlPolicy = urlPolicy;
        this.cipher = cipher;
        this.limits = limits;
        this.json = json;
        this.log = log;
    }

    /** @param secret shown only once; the receiver needs it to verify signatures */
    public record NewEndpoint(Endpoint endpoint, String secret) {
    }

    /**
     * Null fields stay as they are.
     *
     * @param template an empty one means that events are sent as they are again
     */
    public record Changes(@Nullable String url, @Nullable String description, @Nullable List<String> eventTypes,
            @Nullable String template, @Nullable EndpointStatus status) {

        public static Changes to(EndpointStatus status) {
            return new Changes(null, null, null, null, status);
        }

        public static Changes toTemplate(String template) {
            return new Changes(null, null, null, template, null);
        }
    }

    @Transactional
    public NewEndpoint create(UUID tenantId, String consumerKey, String url, String description, List<String> eventTypes) {
        return create(tenantId, consumerKey, url, description, eventTypes, null, Integer.MAX_VALUE);
    }

    /**
     * @param template        null if events are sent as they are
     * @param limitOfConsumer how many endpoints this consumer may have, in addition to the limit of the tenant
     */
    @Transactional
    public NewEndpoint create(UUID tenantId, String consumerKey, String url, String description, List<String> eventTypes,
            @Nullable String template, int limitOfConsumer) {
        urlPolicy.check(url);
        if (template != null) {
            BodyTemplate.parse(json, template);
        }
        Consumer consumer = consumers.get(tenantId, consumerKey);
        checkLimits(tenantId, consumer.id(), limitOfConsumer);
        UUID id = Ids.next();
        jdbc.sql("""
                        insert into endpoint (id, tenant_id, consumer_id, url, description, event_types, template,
                                              template_changed_at, status)
                        values (:id, :tenantId, :consumerId, :url, :description, :eventTypes, :template,
                                case when :template::text is not null then now() end, 'ACTIVE')""")
                .param("id", id).param("tenantId", tenantId).param("consumerId", consumer.id())
                .param("url", url).param("description", description).param("eventTypes", textArray(eventTypes))
                .param("template", template)
                .update();
        String secret = addSecret(id);
        log.add(tenantId, Action.ENDPOINT_CREATED, consumerKey, id, url, "");
        return new NewEndpoint(get(tenantId, consumerKey, id), secret);
    }

    /** The lock puts concurrent calls in order, so that two of them cannot both take the last free place. */
    private void checkLimits(UUID tenantId, UUID consumerId, int limitOfConsumer) {
        jdbc.sql("select id from tenant where id = :id for no key update").param("id", tenantId)
                .query(UUID.class).single();
        int ofConsumer = jdbc.sql("select count(*) from endpoint where consumer_id = :id").param("id", consumerId)
                .query(Integer.class).single();
        if (ofConsumer >= limitOfConsumer) {
            throw new EndpointLimitException(limitOfConsumer, false);
        }
        int limit = limits.of(tenantId).endpoints();
        if (count(tenantId) >= limit) {
            throw new EndpointLimitException(limit, true);
        }
    }

    public int count(UUID tenantId) {
        return jdbc.sql("select count(*) from endpoint where tenant_id = :tenantId").param("tenantId", tenantId)
                .query(Integer.class).single();
    }

    public Endpoint get(UUID tenantId, String consumerKey, UUID id) {
        return find(tenantId, consumerKey, id, "");
    }

    /** Nobody else can change it until the end of the transaction. */
    private Endpoint lock(UUID tenantId, String consumerKey, UUID id) {
        return find(tenantId, consumerKey, id, " for update of e");
    }

    private Endpoint find(UUID tenantId, String consumerKey, UUID id, String lock) {
        return jdbc.sql("select " + COLUMNS + """
                         from endpoint e join consumer c on c.id = e.consumer_id
                        where e.id = :id and e.tenant_id = :tenantId and c.key = :consumer""" + lock)
                .param("id", id).param("tenantId", tenantId).param("consumer", consumerKey)
                .query(EndpointService::map).optional().orElseThrow(() -> new NotFoundException("endpoint"));
    }

    public Page<Endpoint> list(UUID tenantId, String consumerKey, @Nullable UUID cursor, int limit) {
        Consumer consumer = consumers.get(tenantId, consumerKey);
        return Page.of(jdbc.sql("select " + COLUMNS + """
                         from endpoint e where e.consumer_id = :consumerId and e.id < :cursor
                        order by e.id desc limit :limit""")
                .param("consumerId", consumer.id()).param("cursor", cursor == null ? Page.START : cursor)
                .param("limit", limit + 1)
                .query(EndpointService::map).list(), limit, Endpoint::id);
    }

    @Transactional
    public Endpoint update(UUID tenantId, String consumerKey, UUID id, Changes changes) {
        if (changes.url() != null) {
            urlPolicy.check(changes.url());
        }
        if (changes.template() != null && !changes.template().isEmpty()) {
            BodyTemplate.parse(json, changes.template());
        }
        Endpoint before = lock(tenantId, consumerKey, id);
        jdbc.sql("""
                        update endpoint set
                            url = coalesce(:url::text, url),
                            description = coalesce(:description::text, description),
                            event_types = coalesce(:eventTypes::text[], event_types),
                            template = nullif(coalesce(:template::text, template), ''),
                            template_changed_at = case
                                when nullif(coalesce(:template::text, template), '') is distinct from template then now()
                                else template_changed_at end,
                            status = coalesce(:status::text, status),
                            status_reason = case when :status::text is null then status_reason end,
                            updated_at = now()
                        where id = :id""")
                .param("url", changes.url()).param("description", changes.description())
                .param("eventTypes", changes.eventTypes() == null ? null : textArray(changes.eventTypes()))
                .param("template", changes.template())
                .param("status", changes.status() == null ? null : changes.status().name())
                .param("id", id).update();
        // a new URL or an explicit activation is a fresh start: old failures say nothing about it
        if (changes.url() != null || changes.status() == EndpointStatus.ACTIVE) {
            jdbc.sql("""
                            update endpoint set consecutive_failures = 0, failing_since = null, circuit_open_until = null,
                                                reported = null
                            where id = :id""").param("id", id).update();
        }
        Endpoint after = get(tenantId, consumerKey, id);
        log(tenantId, consumerKey, before, after);
        return after;
    }

    private void log(UUID tenantId, String consumerKey, Endpoint before, Endpoint after) {
        if (before.status() != after.status()) {
            log.add(tenantId, after.status() == EndpointStatus.ACTIVE ? Action.ENDPOINT_ACTIVATED : Action.ENDPOINT_PAUSED,
                    consumerKey, after.id(), after.url(), "");
        }
        Difference difference = new Difference().compare("URL", before.url(), after.url())
                .compare("events", events(before), events(after))
                .compare("description", quoted(before.description()), quoted(after.description()))
                .mention(after.template() == null ? "template removed" : before.template() == null ? "template added"
                        : "template changed", before.template(), after.template());
        if (!difference.isEmpty()) {
            log.add(tenantId, Action.ENDPOINT_CHANGED, consumerKey, after.id(), after.url(), difference.toString());
        }
    }

    private static String events(Endpoint endpoint) {
        return endpoint.eventTypes().isEmpty() ? "every" : String.join(", ", endpoint.eventTypes());
    }

    private static @Nullable String quoted(String text) {
        return text.isEmpty() ? null : "“" + text + "”";
    }

    @Transactional
    public void delete(UUID tenantId, String consumerKey, UUID id) {
        String url = get(tenantId, consumerKey, id).url();
        if (jdbc.sql("delete from endpoint where id = :id").param("id", id).update() > 0) {
            log.add(tenantId, Action.ENDPOINT_DELETED, consumerKey, id, url, "");
        }
    }

    /**
     * Adds a new secret and lets the current ones expire after the overlap. During the overlap requests carry a
     * signature for each secret, so the receiver can switch at any moment without losing a webhook.
     */
    @Transactional
    public String rotateSecret(UUID tenantId, String consumerKey, UUID id, Duration overlap) {
        // concurrent rotations must not both see the same "current" secret
        String url = lock(tenantId, consumerKey, id).url();
        jdbc.sql("delete from endpoint_secret where endpoint_id = :id and expires_at <= now()").param("id", id).update();
        jdbc.sql("""
                        update endpoint_secret
                        set expires_at = least(expires_at, now() + :overlapMs * interval '1 millisecond')
                        where endpoint_id = :id""")
                .param("overlapMs", overlap.toMillis()).param("id", id).update();
        log.add(tenantId, Action.SECRET_REPLACED, consumerKey, id, url, overlap.isZero() ? "the old one stopped working at once"
                : "the old one worked for another " + (overlap.equals(Duration.ofHours(1)) ? "hour" : overlap.toHours() + " hours"));
        return addSecret(id);
    }

    /** Expired secrets are not used any more, so there is no reason to keep them. */
    @Scheduled(fixedDelayString = "1h")
    void deleteExpiredSecrets() {
        jdbc.sql("delete from endpoint_secret where expires_at <= now()").update();
    }

    private String addSecret(UUID endpointId) {
        SigningSecret secret = SigningSecret.generate();
        jdbc.sql("insert into endpoint_secret (id, endpoint_id, ciphertext) values (:id, :endpointId, :ciphertext)")
                .param("id", Ids.next()).param("endpointId", endpointId)
                .param("ciphertext", cipher.encrypt(secret, endpointId)).update();
        return secret.serialize();
    }

    private static SqlArrayValue textArray(List<String> values) {
        return new SqlArrayValue("text", values.toArray());
    }

    private static Endpoint map(ResultSet rs, int row) throws SQLException {
        return new Endpoint(rs.getObject("id", UUID.class), rs.getString("url"), rs.getString("description"),
                List.of((String[]) rs.getArray("event_types").getArray()), rs.getString("template"),
                EndpointStatus.valueOf(rs.getString("status")), rs.getString("status_reason"),
                new Endpoint.Health(rs.getInt("consecutive_failures"), instant(rs, "failing_since"),
                        instant(rs, "circuit_open_until")),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                rs.getObject("updated_at", OffsetDateTime.class).toInstant());
    }

    private static @Nullable Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
