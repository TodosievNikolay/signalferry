package io.github.todosievnikolay.signalferry.consumer;

import io.github.todosievnikolay.signalferry.config.Ids;
import io.github.todosievnikolay.signalferry.web.InvalidRequestException;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import io.github.todosievnikolay.signalferry.web.Page;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class ConsumerService {

    private static final RowMapper<Consumer> MAPPER = (rs, row) -> new Consumer(rs.getObject("id", UUID.class),
            rs.getString("key"), rs.getString("name"), rs.getObject("created_at", OffsetDateTime.class).toInstant());

    private final JdbcClient jdbc;

    ConsumerService(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Creates or renames. Safe to repeat, so the tenant can call it every time one of its customers is saved. */
    @Transactional
    public Consumer put(UUID tenantId, String key, String name) {
        if (!key.matches(Consumer.KEY_PATTERN)) {
            throw new InvalidRequestException("a consumer key has 1 to 100 letters, digits, dots, dashes or underscores "
                    + "and starts with a letter or a digit");
        }
        return jdbc.sql("""
                        insert into consumer (id, tenant_id, key, name) values (:id, :tenantId, :key, :name)
                        on conflict (tenant_id, key) do update set name = excluded.name
                        returning id, key, name, created_at""")
                .param("id", Ids.next()).param("tenantId", tenantId).param("key", key).param("name", name)
                .query(MAPPER).single();
    }

    public Consumer get(UUID tenantId, String key) {
        return jdbc.sql("select id, key, name, created_at from consumer where tenant_id = :tenantId and key = :key")
                .param("tenantId", tenantId).param("key", key)
                .query(MAPPER).optional().orElseThrow(() -> new NotFoundException("consumer"));
    }

    public Page<Consumer> list(UUID tenantId, @Nullable UUID cursor, int limit) {
        return Page.of(jdbc.sql("""
                        select id, key, name, created_at from consumer
                        where tenant_id = :tenantId and id < :cursor order by id desc limit :limit""")
                .param("tenantId", tenantId).param("cursor", cursor == null ? Page.START : cursor)
                .param("limit", limit + 1)
                .query(MAPPER).list(), limit, Consumer::id);
    }

    /** Removes the consumer together with its endpoints, messages and history. */
    @Transactional
    public void delete(UUID tenantId, String key) {
        int deleted = jdbc.sql("delete from consumer where tenant_id = :tenantId and key = :key")
                .param("tenantId", tenantId).param("key", key).update();
        if (deleted == 0) {
            throw new NotFoundException("consumer");
        }
    }
}
