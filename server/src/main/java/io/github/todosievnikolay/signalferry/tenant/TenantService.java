package io.github.todosievnikolay.signalferry.tenant;

import io.github.todosievnikolay.signalferry.activity.Action;
import io.github.todosievnikolay.signalferry.activity.ActivityLog;
import io.github.todosievnikolay.signalferry.config.Hashing;
import io.github.todosievnikolay.signalferry.config.Ids;
import io.github.todosievnikolay.signalferry.web.ConflictException;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import io.github.todosievnikolay.signalferry.web.Page;
import java.security.SecureRandom;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Arrays;
import java.util.Base64;
import java.util.EnumSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.support.SqlArrayValue;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TenantService {

    private static final String KEY_PREFIX = "sf_";
    private static final int VISIBLE_CHARS = 10;
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final String UNSEEN = "(k.last_used_at is null or k.last_used_at < now() - interval '1 minute')";

    private final JdbcClient jdbc;
    private final ActivityLog log;
    private final LimitService limits;

    TenantService(JdbcClient jdbc, LimitService limits, ActivityLog log) {
        this.jdbc = jdbc;
        this.limits = limits;
        this.log = log;
    }

    /** @param apiKey it may do everything; this is the only time it is shown */
    public record NewTenant(UUID id, String name, String apiKey) {
    }

    /** @param messages stored in this calendar month (UTC) */
    public record Listed(UUID id, String name, Instant createdAt, long messages, TenantLimits limits) {
    }

    /**
     * @param key    the full key; this is the only time it is shown
     * @param rights null: it may do everything
     */
    public record NewApiKey(UUID id, String name, @Nullable Set<KeyRight> rights, String key) {
    }

    @Transactional
    public NewTenant createTenant(String name) {
        UUID id = create(name);
        return new NewTenant(id, name, createKey(id, "default", null).key());
    }

    /** Without an API key: people who sign up in the dashboard create their keys there. */
    @Transactional
    public UUID create(String name) {
        UUID id = Ids.next();
        jdbc.sql("insert into tenant (id, name) values (:id, :name)").param("id", id).param("name", name).update();
        return id;
    }

    /** @return whether it was missing */
    @Transactional
    public boolean createIfMissing(UUID id, String name) {
        return jdbc.sql("insert into tenant (id, name) values (:id, :name) on conflict (id) do nothing")
                .param("id", id).param("name", name).update() == 1;
    }

    public String name(UUID id) {
        return jdbc.sql("select name from tenant where id = :id").param("id", id).query(String.class)
                .optional().orElseThrow(() -> new NotFoundException("tenant"));
    }

    Page<Listed> list(@Nullable UUID cursor, int limit) {
        return Page.of(jdbc.sql("select t.id, t.name, t.created_at, " + LimitService.COLUMNS + """
                        , (select coalesce(sum(c.messages), 0) from message_count c where c.tenant_id = t.id
                              and c.month = date_trunc('month', now() at time zone 'UTC')::date) as messages
                        from tenant t where t.id < :cursor order by t.id desc limit :limit""")
                .param("cursor", cursor == null ? Page.START : cursor).param("limit", limit + 1)
                .query((rs, row) -> new Listed(rs.getObject("id", UUID.class), rs.getString("name"),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant(), rs.getLong("messages"),
                        limits.read(rs)))
                .list(), limit, Listed::id);
    }

    /**
     * Stores a plain SHA-256 of the key. A slow password hash is not needed: the key has 256 random bits, so nobody
     * can guess it from the hash, and the hash is computed on every request.
     *
     * @param rights at least one, or null for everything
     */
    @Transactional
    public NewApiKey createKey(UUID tenantId, String name, @Nullable Set<KeyRight> rights) {
        byte[] random = new byte[32];
        RANDOM.nextBytes(random);
        String key = KEY_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        UUID id = Ids.next();
        jdbc.sql("""
                        insert into api_key (id, tenant_id, name, rights, prefix, key_hash)
                        values (:id, :tenantId, :name, :rights::text[], :prefix, :hash)""")
                .param("id", id).param("tenantId", tenantId).param("name", name)
                .param("rights", rights == null ? null
                        : new SqlArrayValue("text", rights.stream().sorted().map(KeyRight::name).toArray()))
                .param("prefix", key.substring(0, VISIBLE_CHARS)).param("hash", Hashing.sha256(key))
                .update();
        log.add(tenantId, Action.KEY_CREATED, id, name, rights == null ? "may do everything"
                : "may only: " + rights.stream().sorted().map(KeyRight::label).collect(Collectors.joining(", ")));
        return new NewApiKey(id, name, rights, key);
    }

    public List<ApiKey> listKeys(UUID tenantId) {
        return jdbc.sql("""
                        select id, name, prefix, rights, created_at, last_used_at, revoked_at from api_key
                        where tenant_id = :tenantId order by id desc""")
                .param("tenantId", tenantId)
                .query((rs, row) -> new ApiKey(rs.getObject("id", UUID.class), rs.getString("name"),
                        rs.getString("prefix"), rights(rs),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                        instant(rs, "last_used_at"), instant(rs, "revoked_at")))
                .list();
    }

    private static @Nullable Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime value = rs.getObject(column, OffsetDateTime.class);
        return value == null ? null : value.toInstant();
    }

    private static @Nullable Set<KeyRight> rights(ResultSet rs) throws SQLException {
        Array names = rs.getArray("rights");
        return names == null ? null : Arrays.stream((String[]) names.getArray()).map(KeyRight::valueOf)
                .collect(Collectors.toCollection(() -> EnumSet.noneOf(KeyRight.class)));
    }

    @Transactional
    public void revokeKey(TenantPrincipal caller, UUID keyId) {
        if (caller.apiKeyId().equals(keyId)) {
            throw new ConflictException("a key cannot revoke itself; use another key, so you do not lock yourself out");
        }
        revokeKey(caller.tenantId(), keyId);
    }

    @Transactional
    public void revokeKey(UUID tenantId, UUID keyId) {
        record Revoked(String name, boolean before) {
        }
        Revoked key = jdbc.sql("""
                        update api_key set revoked_at = coalesce(revoked_at, now())
                        where id = :id and tenant_id = :tenantId
                        returning new.name, old.revoked_at is not null as before""")
                .param("id", keyId).param("tenantId", tenantId)
                .query((rs, row) -> new Revoked(rs.getString("name"), rs.getBoolean("before")))
                .optional().orElseThrow(() -> new NotFoundException("API key"));
        if (!key.before()) {
            log.add(tenantId, Action.KEY_REVOKED, keyId, key.name(), "");
        }
    }

    public Optional<TenantPrincipal> authenticate(String key) {
        Optional<Found> found = jdbc.sql("select k.tenant_id, k.id, k.name, k.rights, " + UNSEEN + " as unseen, "
                        + LimitService.COLUMNS + """
                         from api_key k join tenant t on t.id = k.tenant_id
                        where k.key_hash = :hash and k.revoked_at is null""")
                .param("hash", Hashing.sha256(key))
                .query((rs, row) -> new Found(new TenantPrincipal(rs.getObject("tenant_id", UUID.class),
                        rs.getObject("id", UUID.class), rs.getString("name"), rights(rs), limits.read(rs)), rs.getBoolean("unseen")))
                .optional();
        found.filter(Found::unseen).ifPresent(it -> remember(it.caller().apiKeyId()));
        return found.map(Found::caller);
    }

    private record Found(TenantPrincipal caller, boolean unseen) {
    }

    /** One write in a minute and not one per request. Of many requests at the same time one writes, and none waits. */
    private void remember(UUID keyId) {
        jdbc.sql("update api_key set last_used_at = now() where id in (select k.id from api_key k where k.id = :id and "
                + UNSEEN + " for update skip locked)").param("id", keyId).update();
    }
}
