package io.github.todosievnikolay.signalferry.tenant;

import io.github.todosievnikolay.signalferry.config.Hashing;
import io.github.todosievnikolay.signalferry.config.Ids;
import io.github.todosievnikolay.signalferry.web.ConflictException;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import io.github.todosievnikolay.signalferry.web.Page;
import java.security.SecureRandom;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class TenantService {

    private static final String KEY_PREFIX = "sf_";
    private static final int VISIBLE_CHARS = 10;
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcClient jdbc;
    private final LimitService limits;

    TenantService(JdbcClient jdbc, LimitService limits) {
        this.jdbc = jdbc;
        this.limits = limits;
    }

    public record NewTenant(UUID id, String name, String apiKey) {
    }

    /** @param messages stored in this calendar month (UTC) */
    public record Listed(UUID id, String name, Instant createdAt, long messages, TenantLimits limits) {
    }

    /** @param key the full key; this is the only time it is shown */
    public record NewApiKey(UUID id, String name, String key) {
    }

    @Transactional
    public NewTenant createTenant(String name) {
        UUID id = create(name);
        return new NewTenant(id, name, createKey(id, "default").key());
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
     */
    @Transactional
    public NewApiKey createKey(UUID tenantId, String name) {
        byte[] random = new byte[32];
        RANDOM.nextBytes(random);
        String key = KEY_PREFIX + Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        UUID id = Ids.next();
        jdbc.sql("""
                        insert into api_key (id, tenant_id, name, prefix, key_hash)
                        values (:id, :tenantId, :name, :prefix, :hash)""")
                .param("id", id).param("tenantId", tenantId).param("name", name)
                .param("prefix", key.substring(0, VISIBLE_CHARS)).param("hash", Hashing.sha256(key))
                .update();
        return new NewApiKey(id, name, key);
    }

    public List<ApiKey> listKeys(UUID tenantId) {
        return jdbc.sql("""
                        select id, name, prefix, created_at, revoked_at from api_key
                        where tenant_id = :tenantId order by id desc""")
                .param("tenantId", tenantId)
                .query((rs, row) -> {
                    OffsetDateTime revokedAt = rs.getObject("revoked_at", OffsetDateTime.class);
                    return new ApiKey(rs.getObject("id", UUID.class), rs.getString("name"), rs.getString("prefix"),
                            rs.getObject("created_at", OffsetDateTime.class).toInstant(),
                            revokedAt == null ? null : revokedAt.toInstant());
                })
                .list();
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
        int updated = jdbc.sql("""
                        update api_key set revoked_at = coalesce(revoked_at, now())
                        where id = :id and tenant_id = :tenantId""")
                .param("id", keyId).param("tenantId", tenantId).update();
        if (updated == 0) {
            throw new NotFoundException("API key");
        }
    }

    public Optional<TenantPrincipal> authenticate(String key) {
        return jdbc.sql("select k.tenant_id, k.id, " + LimitService.COLUMNS + """
                         from api_key k join tenant t on t.id = k.tenant_id
                        where k.key_hash = :hash and k.revoked_at is null""")
                .param("hash", Hashing.sha256(key))
                .query((rs, row) -> new TenantPrincipal(rs.getObject("tenant_id", UUID.class),
                        rs.getObject("id", UUID.class), limits.read(rs)))
                .optional();
    }
}
