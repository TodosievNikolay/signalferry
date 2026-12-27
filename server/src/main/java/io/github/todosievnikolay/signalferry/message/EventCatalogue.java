package io.github.todosievnikolay.signalferry.message;

import io.github.todosievnikolay.signalferry.activity.Action;
import io.github.todosievnikolay.signalferry.activity.ActivityLog;
import io.github.todosievnikolay.signalferry.consumer.Consumer;
import io.github.todosievnikolay.signalferry.web.ConflictException;
import io.github.todosievnikolay.signalferry.web.InvalidRequestException;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * The events that a tenant sends, described for its customers. It has no influence on what is delivered: if a new version
 * of an application sends an event before somebody has described it, this event must not get lost.
 */
@Service
public class EventCatalogue {

    public static final int MAX_DESCRIPTION = 500;
    /** Characters, written without unnecessary spaces. */
    public static final int MAX_EXAMPLE = 10_000;
    static final int MAX_SIZE = 200;

    private static final int RECENT_CONSUMERS = 100;
    private static final int RECENT_MESSAGES = 50;
    private static final int MAX_MISSING = 20;
    private static final RowMapper<EventType> MAPPER = (rs, row) ->
            new EventType(rs.getString("name"), rs.getString("description"), rs.getString("example"));

    private final JdbcClient jdbc;
    private final ActivityLog log;
    private final JsonMapper json;

    EventCatalogue(JdbcClient jdbc, JsonMapper json, ActivityLog log) {
        this.jdbc = jdbc;
        this.json = json;
        this.log = log;
    }

    public List<EventType> list(UUID tenantId) {
        return jdbc.sql("select name, description, example from event_type where tenant_id = :tenantId order by name")
                .param("tenantId", tenantId).query(MAPPER).list();
    }

    public boolean isEmpty(UUID tenantId) {
        return !jdbc.sql("select exists (select 1 from event_type where tenant_id = :tenantId)")
                .param("tenantId", tenantId).query(Boolean.class).single();
    }

    public Optional<EventType> find(UUID tenantId, String name) {
        return jdbc.sql("select name, description, example from event_type where tenant_id = :tenantId and name = :name")
                .param("tenantId", tenantId).param("name", name).query(MAPPER).optional();
    }

    /** What this consumer can get. The team of the tenant gets what SignalFerry itself has to say. */
    public List<EventType> listFor(UUID tenantId, Consumer consumer) {
        return consumer.forNotices() ? NoticeType.list() : list(tenantId);
    }

    Optional<EventType> findFor(UUID tenantId, Consumer consumer, String name) {
        return consumer.forNotices()
                ? NoticeType.list().stream().filter(type -> type.name().equals(name)).findFirst() : find(tenantId, name);
    }

    /** Adds or replaces. Safe to repeat, so an application can describe its events every time it is deployed. */
    @Transactional
    public EventType put(UUID tenantId, String name, String description, @Nullable JsonNode example) {
        if (name.length() > EventTypes.MAX_LENGTH || !name.matches(EventTypes.NAME_PATTERN)) {
            throw new InvalidRequestException("the name of an event consists of letters, digits, dashes and underscores, "
                    + "with dots between the words");
        }
        String text = example == null || example.isNull() ? null : json.writeValueAsString(example);
        if (text != null && text.length() > MAX_EXAMPLE) {
            throw new InvalidRequestException("the example is longer than " + MAX_EXAMPLE + " characters");
        }
        try {
            // every page with this example shows it like this
            json.readTree(json.writeValueAsString(Envelope.of(json, name, Instant.EPOCH, example)));
        } catch (JacksonException e) {
            throw new InvalidRequestException("the example has too many levels");
        }
        // one after the other, or two calls at the same time could go over the limit together
        jdbc.sql("select id from tenant where id = :id for no key update").param("id", tenantId)
                .query(UUID.class).single();
        int others = jdbc.sql("select count(*) from event_type where tenant_id = :tenantId and name <> :name")
                .param("tenantId", tenantId).param("name", name).query(Integer.class).single();
        if (others >= MAX_SIZE) {
            throw new ConflictException("the limit of " + MAX_SIZE + " event types is reached");
        }
        record Saved(EventType type, boolean added, boolean changed) {
        }
        Saved saved = jdbc.sql("""
                        insert into event_type (tenant_id, name, description, example)
                        values (:tenantId, :name, :description, :example)
                        on conflict (tenant_id, name) do update
                            set description = excluded.description, example = excluded.example
                        returning new.name, new.description, new.example, old.name is null as added,
                                  (old.description, old.example) is distinct from (new.description, new.example) as changed""")
                .param("tenantId", tenantId).param("name", name).param("description", description).param("example", text)
                .query((rs, row) -> new Saved(MAPPER.mapRow(rs, row), rs.getBoolean("added"), rs.getBoolean("changed")))
                .single();
        // an application may describe its events with every start
        if (saved.added() || saved.changed()) {
            log.add(tenantId, saved.added() ? Action.EVENT_TYPE_ADDED : Action.EVENT_TYPE_CHANGED, null, name, "");
        }
        return saved.type();
    }

    /** Endpoints that have chosen this event keep it. */
    @Transactional
    public void delete(UUID tenantId, String name) {
        int deleted = jdbc.sql("delete from event_type where tenant_id = :tenantId and name = :name")
                .param("tenantId", tenantId).param("name", name).update();
        if (deleted == 0) {
            throw new NotFoundException("event type");
        }
        log.add(tenantId, Action.EVENT_TYPE_REMOVED, null, name, "");
    }

    /**
     * What was sent lately, but nobody has described. It looks at messages and not at deliveries: an event that nobody
     * knows is probably one that no endpoint has asked for. A sample of them is enough for a hint. What comes in through a
     * source is left out: other programs have hundreds of events, and nobody here has given them their names. The same is
     * true for notices.
     */
    public List<String> missing(UUID tenantId) {
        return jdbc.sql("""
                        select distinct m.event_type
                        from (select id from consumer where tenant_id = :tenantId and not notices
                              order by id desc limit :consumers) c
                        cross join lateral (
                            select event_type, test from message
                            where consumer_id = c.id order by id desc limit :messages) m
                        -- tests before version 8 of the database have only their name
                        where not m.test and m.event_type <> :test and not exists (
                            select 1 from event_type t where t.tenant_id = :tenantId and t.name = m.event_type)
                          and not exists (
                            select 1 from source s where s.tenant_id = :tenantId and starts_with(m.event_type, s.name || '.'))
                        order by m.event_type limit :limit""")
                .param("tenantId", tenantId).param("consumers", RECENT_CONSUMERS).param("messages", RECENT_MESSAGES)
                .param("test", MessageService.TEST_EVENT).param("limit", MAX_MISSING).query(String.class).list();
    }
}
