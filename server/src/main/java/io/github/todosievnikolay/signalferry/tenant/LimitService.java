package io.github.todosievnikolay.signalferry.tenant;

import io.github.todosievnikolay.signalferry.config.SignalFerryProperties;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Every limit has a default for the whole installation, and the operator can set another value for one tenant. */
@Service
public class LimitService {

    /** For queries that already read the table {@code tenant t}. */
    static final String COLUMNS = "t.messages_per_second, t.max_endpoints, t.max_payload_bytes, t.retention_days";

    private final JdbcClient jdbc;
    private final SignalFerryProperties.Limits defaults;
    /** The server does not read larger requests at all, so a higher limit for the payload would promise too much. */
    private final int maxRequestBytes;

    LimitService(JdbcClient jdbc, SignalFerryProperties properties) {
        this.jdbc = jdbc;
        this.defaults = properties.limits();
        this.maxRequestBytes = Math.toIntExact(properties.maxRequestSize().toBytes());
    }

    /** Null means the default. */
    public record Overrides(@Nullable Integer messagesPerSecond, @Nullable Integer endpoints,
            @Nullable Integer payloadBytes, @Nullable Integer retentionDays) {
    }

    public TenantLimits of(UUID tenantId) {
        return jdbc.sql("select " + COLUMNS + " from tenant t where t.id = :id").param("id", tenantId)
                .query((rs, row) -> read(rs)).optional().orElseThrow(() -> new NotFoundException("tenant"));
    }

    /** Replaces all four values. A shorter retention deletes the older messages with the next clean-up. */
    @Transactional
    public TenantLimits change(UUID tenantId, Overrides overrides) {
        jdbc.sql("""
                        update tenant set messages_per_second = :messages, max_endpoints = :endpoints,
                                          max_payload_bytes = :payload, retention_days = :retention
                        where id = :id""")
                .param("messages", overrides.messagesPerSecond()).param("endpoints", overrides.endpoints())
                .param("payload", overrides.payloadBytes()).param("retention", overrides.retentionDays())
                .param("id", tenantId).update();
        return of(tenantId);
    }

    TenantLimits read(ResultSet rs) throws SQLException {
        return new TenantLimits(
                or(rs, "messages_per_second", defaults.messagesPerSecond()),
                or(rs, "max_endpoints", defaults.endpoints()),
                Math.min(or(rs, "max_payload_bytes", Math.toIntExact(defaults.payload().toBytes())), maxRequestBytes),
                or(rs, "retention_days", defaults.retentionDays()));
    }

    private static int or(ResultSet rs, String column, int fallback) throws SQLException {
        Integer value = rs.getObject(column, Integer.class);
        return value == null ? fallback : value;
    }
}
