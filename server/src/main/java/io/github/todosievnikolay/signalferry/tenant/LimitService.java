package io.github.todosievnikolay.signalferry.tenant;

import io.github.todosievnikolay.signalferry.activity.Action;
import io.github.todosievnikolay.signalferry.activity.ActivityLog;
import io.github.todosievnikolay.signalferry.activity.Difference;
import io.github.todosievnikolay.signalferry.config.SignalFerryProperties;
import io.github.todosievnikolay.signalferry.web.InvalidRequestException;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.List;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Every limit comes from the first of these places that has one: what the operator has set for this tenant, its plan, and
 * the default of the whole installation.
 */
@Service
public class LimitService implements SmartInitializingSingleton {

    /** For queries that already read the table {@code tenant t}. */
    static final String COLUMNS =
            "t.plan, t.messages_per_second, t.max_endpoints, t.max_payload_bytes, t.retention_days, t.messages_per_month";

    private final JdbcClient jdbc;
    private final SignalFerryProperties.Limits defaults;
    private final List<SignalFerryProperties.Plan> plans;
    /** The server does not read larger requests at all, so a higher limit for the payload would promise too much. */
    private final int maxRequestBytes;
    private final ActivityLog log;

    LimitService(JdbcClient jdbc, SignalFerryProperties properties, ActivityLog log) {
        this.jdbc = jdbc;
        this.defaults = properties.limits();
        this.plans = List.copyOf(properties.plans());
        this.maxRequestBytes = Math.toIntExact(properties.maxRequestSize().toBytes());
        this.log = log;
    }

    /** Stops the start: a customer whose plan is missing in the settings by mistake must not lose what it pays for. */
    @Override
    public void afterSingletonsInstantiated() {
        if (plans.isEmpty()) {
            return;
        }
        List<String> unknown = jdbc.sql("select distinct plan from tenant where plan is not null order by plan")
                .query(String.class).list().stream().filter(id -> plan(id) == null).toList();
        if (!unknown.isEmpty()) {
            throw new IllegalStateException("there are tenants with the plan " + String.join(", ", unknown)
                    + ", but signalferry.plans does not contain it");
        }
    }

    /** All plans of this installation, or none. */
    public List<SignalFerryProperties.Plan> plans() {
        return plans;
    }

    /** @param id null for a tenant that nobody has given a plan */
    private SignalFerryProperties.@Nullable Plan plan(@Nullable String id) {
        if (id == null) {
            return plans.isEmpty() ? null : plans.getFirst();
        }
        return plans.stream().filter(plan -> plan.id().equals(id)).findFirst().orElse(null);
    }

    /** Null means what the plan says, or the default. */
    public record Overrides(@Nullable Integer messagesPerSecond, @Nullable Integer endpoints,
            @Nullable Integer payloadBytes, @Nullable Integer retentionDays, @Nullable Long messagesPerMonth) {
    }

    public TenantLimits of(UUID tenantId) {
        return jdbc.sql("select " + COLUMNS + " from tenant t where t.id = :id").param("id", tenantId)
                .query((rs, row) -> read(rs)).optional().orElseThrow(() -> new NotFoundException("tenant"));
    }

    /** Replaces all five values. A shorter retention deletes the older messages with the next clean-up. */
    @Transactional
    public TenantLimits change(UUID tenantId, Overrides overrides) {
        TenantLimits before = of(tenantId);
        jdbc.sql("""
                        update tenant set messages_per_second = :messages, max_endpoints = :endpoints,
                                          max_payload_bytes = :payload, retention_days = :retention,
                                          messages_per_month = :monthly
                        where id = :id""")
                .param("messages", overrides.messagesPerSecond()).param("endpoints", overrides.endpoints())
                .param("payload", overrides.payloadBytes()).param("retention", overrides.retentionDays())
                .param("monthly", overrides.messagesPerMonth()).param("id", tenantId).update();
        return logged(tenantId, Action.LIMITS_CHANGED, before);
    }

    /** Counts from the next request. What the operator has set for this tenant stays and still comes first. */
    @Transactional
    public TenantLimits changePlan(UUID tenantId, String planId) {
        if (plan(planId) == null) {
            throw new InvalidRequestException(plans.isEmpty() ? "this installation has no plans"
                    : "the plans are " + plans.stream().map(SignalFerryProperties.Plan::id).collect(Collectors.joining(", ")));
        }
        TenantLimits before = of(tenantId);
        jdbc.sql("update tenant set plan = :plan where id = :id").param("plan", planId).param("id", tenantId).update();
        return logged(tenantId, Action.PLAN_CHANGED, before);
    }

    private TenantLimits logged(UUID tenantId, Action action, TenantLimits before) {
        TenantLimits after = of(tenantId);
        Difference difference = new Difference().compare("plan", before.plan(), after.plan())
                .compare("messages per second", before.messagesPerSecond(), after.messagesPerSecond())
                .compare("endpoints", before.endpoints(), after.endpoints())
                .compare("bytes per payload", before.payloadBytes(), after.payloadBytes())
                .compare("days of history", before.retentionDays(), after.retentionDays())
                .compare("messages per month", before.messagesPerMonth(), after.messagesPerMonth());
        if (!difference.isEmpty()) {
            log.add(tenantId, action, null, "", difference.toString());
        }
        return after;
    }

    TenantLimits read(ResultSet rs) throws SQLException {
        SignalFerryProperties.Plan plan = plan(rs.getString("plan"));
        SignalFerryProperties.Limits usual = plan == null ? defaults : plan.limits();
        Long perMonth = rs.getObject("messages_per_month", Long.class);
        return new TenantLimits(
                or(rs, "messages_per_second", usual.messagesPerSecond()),
                or(rs, "max_endpoints", usual.endpoints()),
                Math.min(or(rs, "max_payload_bytes", Math.toIntExact(usual.payload().toBytes())), maxRequestBytes),
                or(rs, "retention_days", usual.retentionDays()),
                perMonth == null && plan != null ? Long.valueOf(plan.messagesPerMonth()) : perMonth,
                plan != null && plan.softLimit(), plan == null ? null : plan.id());
    }

    private static int or(ResultSet rs, String column, int fallback) throws SQLException {
        Integer value = rs.getObject(column, Integer.class);
        return value == null ? fallback : value;
    }
}
