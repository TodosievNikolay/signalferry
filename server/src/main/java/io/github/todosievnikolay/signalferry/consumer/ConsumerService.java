package io.github.todosievnikolay.signalferry.consumer;

import io.github.todosievnikolay.signalferry.activity.Action;
import io.github.todosievnikolay.signalferry.activity.ActivityLog;
import io.github.todosievnikolay.signalferry.activity.Difference;
import io.github.todosievnikolay.signalferry.config.Ids;
import io.github.todosievnikolay.signalferry.web.InvalidRequestException;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import io.github.todosievnikolay.signalferry.web.Page;
import java.security.SecureRandom;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ConsumerService {

    private static final String NOTICES = "signalferry-notices-";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final RowMapper<Consumer> MAPPER = (rs, row) -> new Consumer(rs.getObject("id", UUID.class),
            rs.getString("key"), rs.getString("name"), rs.getObject("created_at", OffsetDateTime.class).toInstant(),
            rs.getBoolean("notices"));

    private final JdbcClient jdbc;
    private final ActivityLog log;

    ConsumerService(JdbcClient jdbc, ActivityLog log) {
        this.jdbc = jdbc;
        this.log = log;
    }

    /** Creates or renames. Safe to repeat, so the tenant can call it every time one of its customers is saved. */
    @Transactional
    public Consumer put(UUID tenantId, String key, String name) {
        if (!key.matches(Consumer.KEY_PATTERN)) {
            throw new InvalidRequestException("a consumer key has 1 to 100 letters, digits, dots, dashes or underscores "
                    + "and starts with a letter or a digit");
        }
        /** @param before null if there was no such consumer */
        record Saved(Consumer consumer, @Nullable String before) {
        }
        Saved saved = jdbc.sql("""
                        insert into consumer (id, tenant_id, key, name) values (:id, :tenantId, :key, :name)
                        on conflict (tenant_id, key) do update set name = excluded.name
                        returning new.id, new.key, new.name, new.created_at, new.notices, old.name as before""")
                .param("id", Ids.next()).param("tenantId", tenantId).param("key", key).param("name", name)
                .query((rs, row) -> new Saved(MAPPER.mapRow(rs, row), rs.getString("before"))).single();
        // an application may repeat this call all day long, and that is no news
        if (saved.before() == null) {
            log.add(tenantId, Action.CONSUMER_CREATED, key, saved.consumer().id(), key, name.isEmpty() ? "" : "name: " + name);
        } else if (!saved.before().equals(name)) {
            log.add(tenantId, Action.CONSUMER_RENAMED, key, saved.consumer().id(), key,
                    new Difference().compare("name", saved.before(), name).toString());
        }
        return saved.consumer();
    }

    public Consumer get(UUID tenantId, String key) {
        return find(tenantId, key).orElseThrow(() -> new NotFoundException("consumer"));
    }

    public Optional<Consumer> find(UUID tenantId, String key) {
        return jdbc.sql("select id, key, name, created_at, notices from consumer where tenant_id = :tenantId and key = :key")
                .param("tenantId", tenantId).param("key", key).query(MAPPER).optional();
    }

    /** The consumer that gets the notices, if they are on. */
    public Optional<Consumer> forNotices(UUID tenantId) {
        return jdbc.sql("select id, key, name, created_at, notices from consumer where tenant_id = :tenantId and notices")
                .param("tenantId", tenantId).query(MAPPER).optional();
    }

    /**
     * Turns notices on, unless they are on already. Many applications take the name that a customer has chosen as the key of
     * a consumer. So the key ends with a random part: nobody can choose the same one and add an endpoint here, where the
     * addresses of all other customers arrive.
     */
    @Transactional
    public Consumer createForNotices(UUID tenantId) {
        byte[] random = new byte[5];
        RANDOM.nextBytes(random);
        Optional<Consumer> created = jdbc.sql("""
                        insert into consumer (id, tenant_id, key, name, notices) values (:id, :tenantId, :key, :name, true)
                        on conflict (tenant_id) where notices do nothing
                        returning id, key, name, created_at, notices""")
                .param("id", Ids.next()).param("tenantId", tenantId).param("key", NOTICES + HexFormat.of().formatHex(random))
                .param("name", "Notices of SignalFerry").query(MAPPER).optional();
        created.ifPresent(consumer -> {
            // what an earlier consumer for notices was told counts no more, and what happened before is no news
            jdbc.sql("""
                            update endpoint set noticed = null, news = null
                            where tenant_id = :id and (noticed is not null or news is not null)""").param("id", tenantId).update();
            log.add(tenantId, Action.NOTICES_ON, consumer.key(), consumer.id(), consumer.key(), "");
        });
        return created.or(() -> forNotices(tenantId)).orElseThrow();
    }

    /** Turns notices off, unless they are off already. */
    @Transactional
    public void deleteForNotices(UUID tenantId) {
        jdbc.sql("delete from consumer where tenant_id = :tenantId and notices returning id, key, name, created_at, notices")
                .param("tenantId", tenantId).query(MAPPER).optional().ifPresent(consumer ->
                        log.add(tenantId, Action.NOTICES_OFF, consumer.key(), consumer.id(), consumer.key(), ""));
    }

    public Page<Consumer> list(UUID tenantId, @Nullable UUID cursor, int limit) {
        return Page.of(jdbc.sql("""
                        select id, key, name, created_at, notices from consumer
                        where tenant_id = :tenantId and id < :cursor order by id desc limit :limit""")
                .param("tenantId", tenantId).param("cursor", cursor == null ? Page.START : cursor)
                .param("limit", limit + 1)
                .query(MAPPER).list(), limit, Consumer::id);
    }

    /** Removes the consumer together with its endpoints, messages and history. */
    @Transactional
    public void delete(UUID tenantId, String key) {
        Consumer deleted = jdbc.sql("""
                        delete from consumer where tenant_id = :tenantId and key = :key
                        returning id, key, name, created_at, notices""")
                .param("tenantId", tenantId).param("key", key)
                .query(MAPPER).optional().orElseThrow(() -> new NotFoundException("consumer"));
        log.add(tenantId, Action.CONSUMER_DELETED, key, deleted.id(), key,
                deleted.name().isEmpty() ? "" : "name: " + deleted.name());
    }
}
