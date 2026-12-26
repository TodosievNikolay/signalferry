package io.github.todosievnikolay.signalferry.source;

import io.github.todosievnikolay.signalferry.account.DashboardProperties;
import io.github.todosievnikolay.signalferry.activity.Action;
import io.github.todosievnikolay.signalferry.activity.ActivityLog;
import io.github.todosievnikolay.signalferry.config.Ids;
import io.github.todosievnikolay.signalferry.config.Tokens;
import io.github.todosievnikolay.signalferry.consumer.Consumer;
import io.github.todosievnikolay.signalferry.consumer.ConsumerService;
import io.github.todosievnikolay.signalferry.encryption.Encryption;
import io.github.todosievnikolay.signalferry.web.ConflictException;
import io.github.todosievnikolay.signalferry.web.InvalidRequestException;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import java.nio.charset.StandardCharsets;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** The sources of a consumer. What arrives there is the business of {@link SourceReceiver}. */
@Service
public class SourceService {

    /** All sources of a tenant together. */
    static final int MAX_SOURCES = 100;
    static final String PATH = "/in/";

    private static final String COLUMNS = """
            s.id, s.name, s.sender, s.secret is not null as has_secret, s.created_at, s.last_received_at, s.last_refused_at,
            s.last_refusal""";

    private final JdbcClient jdbc;
    private final ConsumerService consumers;
    private final Encryption encryption;
    private final DashboardProperties dashboard;
    private final ActivityLog log;

    SourceService(JdbcClient jdbc, ConsumerService consumers, Encryption encryption, DashboardProperties dashboard,
            ActivityLog log) {
        this.jdbc = jdbc;
        this.consumers = consumers;
        this.encryption = encryption;
        this.dashboard = dashboard;
        this.log = log;
    }

    /**
     * @param secret shown only once: what you enter at the sender, or for the sender OTHER the end of the address; null if it
     *               is the sender who creates the secret
     */
    public record WithSecret(Source source, @Nullable String secret) {

        /** The complete address, which for the sender OTHER contains the secret. */
        public String url() {
            return secret == null ? source.url() : source.url().replace("{secret}", secret);
        }
    }

    @Transactional
    public WithSecret create(UUID tenantId, String consumerKey, String name, Sender sender) {
        if (!name.matches(Source.NAME_PATTERN)) {
            throw new InvalidRequestException("the name of a source has 1 to 50 letters, digits, dashes or underscores");
        }
        Consumer consumer = consumers.get(tenantId, consumerKey);
        // one after the other, or two calls at the same time could go over the limit together
        jdbc.sql("select id from tenant where id = :id for no key update").param("id", tenantId)
                .query(UUID.class).single();
        int existing = jdbc.sql("select count(*) from source where tenant_id = :tenantId").param("tenantId", tenantId)
                .query(Integer.class).single();
        if (existing >= MAX_SOURCES) {
            throw new ConflictException("the limit of " + MAX_SOURCES + " sources is reached");
        }
        UUID id = Ids.next();
        String secret = sender.secretFromUs() ? Tokens.next() : null;
        try {
            jdbc.sql("""
                            insert into source (id, tenant_id, consumer_id, name, sender, secret)
                            values (:id, :tenantId, :consumerId, :name, :sender, :secret)""")
                    .param("id", id).param("tenantId", tenantId).param("consumerId", consumer.id()).param("name", name)
                    .param("sender", sender.name()).param("secret", secret == null ? null : encrypt(secret, id)).update();
        } catch (DuplicateKeyException e) {
            throw new ConflictException("this consumer already has a source with the name " + name);
        }
        log.add(tenantId, Action.SOURCE_CREATED, consumerKey, id, name, "sender: " + sender.label());
        return new WithSecret(get(tenantId, consumerKey, id), secret);
    }

    /**
     * The old secret stops working at once.
     *
     * @param secret what the sender shows; null for a new one from us
     */
    @Transactional
    public WithSecret setSecret(UUID tenantId, String consumerKey, UUID id, @Nullable String secret) {
        Source source = find(tenantId, consumerKey, id, " for update of s");
        Sender sender = source.sender();
        if (sender.secretFromUs() && secret != null) {
            throw new InvalidRequestException("SignalFerry creates this secret itself, and you enter it at the sender");
        }
        if (!sender.secretFromUs()) {
            if (secret == null) {
                throw new InvalidRequestException("the secret is missing; " + sender.label() + " shows it to you");
            }
            sender.checkSecret(secret);
        }
        String next = secret == null ? Tokens.next() : secret;
        jdbc.sql("update source set secret = :secret where id = :id").param("secret", encrypt(next, id)).param("id", id).update();
        log.add(tenantId, Action.SOURCE_SECRET_SET, consumerKey, id, source.name(), "");
        return new WithSecret(get(tenantId, consumerKey, id), secret == null ? next : null);
    }

    private byte[] encrypt(String secret, UUID sourceId) {
        return encryption.encrypt(secret.getBytes(StandardCharsets.UTF_8), sourceId);
    }

    public Source get(UUID tenantId, String consumerKey, UUID id) {
        return find(tenantId, consumerKey, id, "");
    }

    private Source find(UUID tenantId, String consumerKey, UUID id, String lock) {
        return jdbc.sql("select " + COLUMNS + """
                         from source s join consumer c on c.id = s.consumer_id
                        where s.id = :id and s.tenant_id = :tenantId and c.key = :consumer""" + lock)
                .param("id", id).param("tenantId", tenantId).param("consumer", consumerKey)
                .query(this::map).optional().orElseThrow(() -> new NotFoundException("source"));
    }

    /** All of them, sorted by name. */
    public List<Source> list(UUID tenantId, String consumerKey) {
        Consumer consumer = consumers.get(tenantId, consumerKey);
        return jdbc.sql("select " + COLUMNS + " from source s where s.consumer_id = :id order by s.name")
                .param("id", consumer.id()).query(this::map).list();
    }

    /** What has already arrived stays, and it is still delivered. */
    @Transactional
    public void delete(UUID tenantId, String consumerKey, UUID id) {
        Source source = find(tenantId, consumerKey, id, " for update of s");
        jdbc.sql("delete from source where id = :id").param("id", id).update();
        log.add(tenantId, Action.SOURCE_DELETED, consumerKey, id, source.name(), "sender: " + source.sender().label());
    }

    private Source map(ResultSet rs, int row) throws SQLException {
        UUID id = rs.getObject("id", UUID.class);
        Sender sender = Sender.valueOf(rs.getString("sender"));
        Instant refusedAt = instant(rs, "last_refused_at");
        return new Source(id, rs.getString("name"), sender,
                dashboard.link(PATH + id + (sender == Sender.OTHER ? "/{secret}" : "")), rs.getBoolean("has_secret"),
                rs.getObject("created_at", OffsetDateTime.class).toInstant(), instant(rs, "last_received_at"),
                refusedAt == null ? null : new Source.Refusal(refusedAt, rs.getString("last_refusal")));
    }

    private static @Nullable Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }
}
