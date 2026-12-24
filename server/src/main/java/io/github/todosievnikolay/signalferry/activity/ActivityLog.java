package io.github.todosievnikolay.signalferry.activity;

import io.github.todosievnikolay.signalferry.config.Ids;
import io.github.todosievnikolay.signalferry.config.SignalFerryProperties;
import io.github.todosievnikolay.signalferry.web.Page;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.OffsetDateTime;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Who has changed what. An entry is written in the transaction of the change itself, and without one it fails: so there
 * is no change without its entry and no entry about something that did not happen.
 */
@Service
public class ActivityLog {

    private final JdbcClient jdbc;
    private final int keptDays;

    ActivityLog(JdbcClient jdbc, SignalFerryProperties properties) {
        this.jdbc = jdbc;
        this.keptDays = properties.cleanUp().activityDays();
    }

    /** For things that belong to the whole tenant. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void add(UUID tenantId, Action action, @Nullable UUID subjectId, String subject, String detail) {
        write(tenantId, Actor.current(), action, null, subjectId, subject, detail);
    }

    /** @param subject the name, because nobody recognises an id after it was deleted */
    @Transactional(propagation = Propagation.MANDATORY)
    public void add(UUID tenantId, Action action, String consumerKey, @Nullable UUID subjectId, String subject, String detail) {
        write(tenantId, Actor.current(), action, consumerKey, subjectId, subject, detail);
    }

    /** For people who are not signed in at that moment, for example because they are just joining. */
    @Transactional(propagation = Propagation.MANDATORY)
    public void addFor(Acting person, UUID tenantId, Action action, String detail) {
        Actor actor = person.actor();
        write(tenantId, actor, action, null, actor.id(), actor.name(), detail);
    }

    private void write(UUID tenantId, Actor actor, Action action, @Nullable String consumerKey, @Nullable UUID subjectId,
            String subject, String detail) {
        jdbc.sql("""
                        insert into activity (id, tenant_id, actor_kind, actor_id, actor_name, action, consumer_key,
                                              subject_id, subject, detail)
                        values (:id, :tenantId, :kind, :actorId, :actorName, :action, :consumer, :subjectId, :subject, :detail)""")
                .param("id", Ids.next()).param("tenantId", tenantId).param("kind", actor.kind().name())
                .param("actorId", actor.id()).param("actorName", actor.name()).param("action", action.name())
                .param("consumer", consumerKey).param("subjectId", subjectId).param("subject", subject)
                .param("detail", detail).update();
    }

    /** Null means all of them. */
    public record Filter(@Nullable String consumer, Actor.@Nullable Kind by, @Nullable UUID subjectId) {
    }

    public Page<Entry> list(UUID tenantId, Filter filter, @Nullable UUID cursor, int limit) {
        // only the conditions that are needed, so PostgreSQL can use the matching index
        String conditions = (filter.consumer() == null ? "" : " and consumer_key = :consumer")
                + (filter.by() == null ? "" : " and actor_kind = :kind")
                + (filter.subjectId() == null ? "" : " and subject_id = :subjectId");
        return Page.of(jdbc.sql("""
                        select id, at, actor_kind, actor_id, actor_name, action, consumer_key, subject_id, subject, detail
                        from activity where tenant_id = :tenantId and id < :cursor""" + conditions
                        + " order by id desc limit :limit")
                .param("tenantId", tenantId).param("cursor", cursor == null ? Page.START : cursor)
                .param("consumer", filter.consumer()).param("kind", filter.by() == null ? null : filter.by().name())
                .param("subjectId", filter.subjectId()).param("limit", limit + 1)
                .query(ActivityLog::map).list(), limit, Entry::id);
    }

    private static Entry map(ResultSet rs, int row) throws SQLException {
        return new Entry(rs.getObject("id", UUID.class), rs.getObject("at", OffsetDateTime.class).toInstant(),
                new Actor(Actor.Kind.valueOf(rs.getString("actor_kind")), rs.getObject("actor_id", UUID.class),
                        rs.getString("actor_name")),
                Action.valueOf(rs.getString("action")), rs.getString("consumer_key"),
                new Entry.Subject(rs.getObject("subject_id", UUID.class), rs.getString("subject")), rs.getString("detail"));
    }

    public int keptDays() {
        return keptDays;
    }

    /** Ids contain the time, so the primary key leads to the oldest entries. */
    @Scheduled(fixedDelayString = "1h")
    void cleanUp() {
        jdbc.sql("delete from activity where id < uuidv7(make_interval(days => -:days))").param("days", keptDays).update();
    }
}
