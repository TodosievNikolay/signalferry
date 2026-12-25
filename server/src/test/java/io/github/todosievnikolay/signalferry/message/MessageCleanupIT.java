package io.github.todosievnikolay.signalferry.message;

import static io.github.todosievnikolay.signalferry.support.Api.expect;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.ServerTest;
import io.github.todosievnikolay.signalferry.support.TestDatabase;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import org.springframework.transaction.support.TransactionTemplate;

/** The default retention is 30 days, and one batch has 5 messages. The test itself plays the scheduler. */
@ServerTest
@TestPropertySource(properties = "signalferry.dispatcher.enabled=false")
class MessageCleanupIT {

    @LocalServerPort
    private int port;
    @Autowired
    private MessageCleanup cleanup;
    @Autowired
    private JdbcClient jdbc;
    @Autowired
    private TransactionTemplate transactions;
    private Api api;

    @BeforeEach
    void cleanStart() {
        TestDatabase.deleteTenants(jdbc);
        api = Api.newTenant(port);
    }

    @Test
    void messagesOlderThanTheRetentionAreDeletedWithTheirHistory() {
        for (String consumer : List.of("a", "b", "c")) {
            UUID endpoint = endpoint(api, consumer);
            for (int i = 0; i < 6; i++) {
                delivery(message(endpoint, 31), endpoint, "SUCCEEDED");
            }
            delivery(message(endpoint, 29), endpoint, "FAILED");
        }

        cleanup.cleanUp();

        assertThat(count("message")).isEqualTo(3);
        assertThat(count("delivery")).isEqualTo(3);
        assertThat(count("delivery_attempt")).isEqualTo(3);
        assertThat(count("endpoint")).isEqualTo(3);
        assertThat(jdbc.sql("select count(*) from delivery where status = 'FAILED'").query(Integer.class).single()).isEqualTo(3);
    }

    @Test
    void aMessageThatNobodyWantedIsDeletedToo() {
        message(endpoint(api, "a"), 31);

        cleanup.cleanUp();

        assertThat(count("message")).isZero();
    }

    @Test
    void everyTenantCanHaveItsOwnRetention() {
        Api other = Api.newTenant(port);
        UUID mine = endpoint(api, "a");
        UUID theirs = endpoint(other, "a");
        UUID tenant = jdbc.sql("select tenant_id from endpoint where id = :id").param("id", mine).query(UUID.class).single();
        expect(200, new Api(port, Api.ADMIN_TOKEN).put("/admin/tenants/" + tenant + "/limits", "{\"retentionDays\":7}"));
        delivery(message(mine, 8), mine, "SUCCEEDED");
        UUID recent = message(mine, 6);
        UUID kept = message(theirs, 8);

        cleanup.cleanUp();

        assertThat(messages()).containsExactlyInAnyOrder(recent, kept);
    }

    @Test
    void whatIsStillBeingDeliveredStaysButAPausedEndpointKeepsNothingForever() {
        UUID active = endpoint(api, "a");
        UUID paused = endpoint(api, "a");
        expect(200, api.patch("/v1/consumers/a/endpoints/" + paused, "{\"status\":\"PAUSED\"}"));
        UUID running = message(active, 31);
        delivery(running, active, "PENDING");
        delivery(running, paused, "SUCCEEDED");
        delivery(message(paused, 31), paused, "PENDING");

        cleanup.cleanUp();

        assertThat(messages()).containsExactly(running);
        assertThat(count("delivery")).isEqualTo(2);
    }

    @Test
    void aLineGoesOnWhenItsFirstMessagesAreDeleted() {
        UUID endpoint = endpoint(api, "a");
        List<UUID> line = Stream.generate(() -> inLine("order-1")).limit(3).toList();
        UUID other = inLine("order-2");
        expect(200, api.patch("/v1/consumers/a/endpoints/" + endpoint, "{\"status\":\"PAUSED\"}"));
        makeOlder(line.get(0));
        makeOlder(line.get(1));

        cleanup.cleanUp();

        assertThat(messages()).containsExactlyInAnyOrder(line.get(2), other);
        assertThat(jdbc.sql("select count(*) from delivery where blocked").query(Integer.class).single()).isZero();
    }

    /** An event that a receiver never accepts holds up its line for days, and new ones may come faster than old ones go. */
    @Test
    void whatWaitsInALineIsNotKeptForeverEither() {
        endpoint(api, "a");
        UUID first = inLine("order-1");
        UUID old = inLine("order-1");
        UUID recent = inLine("order-1");
        UUID trying = makeOlder(first);
        makeOlder(old);

        cleanup.cleanUp();

        assertThat(messages()).containsExactlyInAnyOrder(trying, recent);
        assertThat(jdbc.sql("select message_id from delivery where not blocked").query(UUID.class).single()).isEqualTo(trying);
    }

    @Test
    void aReplayAtTheSameMomentWins() {
        UUID endpoint = endpoint(api, "a");
        UUID message = message(endpoint, 31);
        UUID delivery = delivery(message, endpoint, "FAILED");

        transactions.executeWithoutResult(replay -> {
            jdbc.sql("update delivery set status = 'PENDING' where id = :id").param("id", delivery).update();
            // sees the old state, has to wait for the row and gives way
            runInAnotherThread();
        });
        cleanup.cleanUp();

        assertThat(messages()).containsExactly(message);
        assertThat(count("delivery")).isEqualTo(1);
    }

    @Test
    void onlyOneNodeCleansUpAtATime() {
        message(endpoint(api, "a"), 31);

        transactions.executeWithoutResult(otherNode -> {
            jdbc.sql("select 1 from pg_advisory_xact_lock(5309113772801)").query(Integer.class).single();
            runInAnotherThread();
        });
        assertThat(count("message")).isEqualTo(1);

        cleanup.cleanUp();
        assertThat(count("message")).isZero();
    }

    // ---- helpers ----

    /** With a transaction and a connection of its own. An exception of the clean-up fails the test. */
    private void runInAnotherThread() {
        CompletableFuture.runAsync(cleanup::cleanUp).join();
    }

    private UUID endpoint(Api tenant, String consumer) {
        tenant.createConsumer(consumer);
        return tenant.createEndpoint(consumer, "https://example.com/hook").id();
    }

    private UUID message(UUID endpoint, int daysAgo) {
        return jdbc.sql("""
                        insert into message (id, tenant_id, consumer_id, event_type, body, request_hash, created_at)
                        select uuidv7(make_interval(days => -:days)), tenant_id, consumer_id, 'a.b', '{}', '\\x00',
                               now() - make_interval(days => :days)
                        from endpoint where id = :endpoint returning id""")
                .param("days", daysAgo).param("endpoint", endpoint).query(UUID.class).single();
    }

    private UUID delivery(UUID message, UUID endpoint, String status) {
        UUID id = jdbc.sql("""
                        insert into delivery (id, tenant_id, message_id, endpoint_id, status, attempt_count)
                        select uuidv7(), tenant_id, id, :endpoint, :status, 1 from message where id = :message returning id""")
                .param("message", message).param("endpoint", endpoint).param("status", status).query(UUID.class).single();
        jdbc.sql("""
                        insert into delivery_attempt (id, delivery_id, number, outcome, duration_ms, started_at)
                        values (uuidv7(), :id, 1, 'REJECTED', 5, now())""").param("id", id).update();
        return id;
    }

    private UUID inLine(String orderingKey) {
        return UUID.fromString(expect(202, api.post("/v1/consumers/a/messages",
                "{\"eventType\":\"a.b\",\"payload\":{},\"orderingKey\":\"" + orderingKey + "\"}")).json().get("id").asString());
    }

    /** The age is in the id. */
    private UUID makeOlder(UUID message) {
        return transactions.execute(status -> {
            UUID id = jdbc.sql("""
                            insert into message (id, tenant_id, consumer_id, event_type, body, ordering_key, request_hash, created_at)
                            select uuidv7(interval '-31 days'), tenant_id, consumer_id, event_type, body, ordering_key,
                                   request_hash, now() - interval '31 days'
                            from message where id = :id returning id""").param("id", message).query(UUID.class).single();
            jdbc.sql("update delivery set message_id = :new where message_id = :old").param("new", id).param("old", message).update();
            jdbc.sql("delete from message where id = :id").param("id", message).update();
            return id;
        });
    }

    private List<UUID> messages() {
        return jdbc.sql("select id from message").query(UUID.class).list();
    }

    private int count(String table) {
        return jdbc.sql("select count(*) from " + table).query(Integer.class).single();
    }
}
