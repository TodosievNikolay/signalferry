package io.github.todosievnikolay.signalferry.usage;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.support.ServerTest;
import org.flywaydb.core.Flyway;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.jdbc.datasource.DriverManagerDataSource;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.test.context.TestPropertySource;

/** An installation that is older than the counter must not start with 0 in the middle of a month. */
@ServerTest
@TestPropertySource(properties = "signalferry.dispatcher.enabled=false")
class CountingStartsIT {

    @Autowired
    private JdbcClient server;
    @Value("${spring.datasource.url}")
    private String url;

    @Test
    void messagesOfThisMonthThatExistAlreadyAreCounted() {
        server.sql("create database before_the_counter").update();
        DriverManagerDataSource old = new DriverManagerDataSource(url.replaceAll("/test_\\d+", "/before_the_counter"), "postgres", "postgres");
        Flyway.configure().dataSource(old).target("8").load().migrate();
        JdbcClient jdbc = JdbcClient.create(old);
        jdbc.sql("""
                insert into tenant (id, name) values (uuidv7(), 'busy'), (uuidv7(), 'quiet');
                insert into consumer (id, tenant_id, key, name) select uuidv7(), id, 'shop', 'shop' from tenant;
                insert into message (id, tenant_id, consumer_id, event_type, body, request_hash, created_at)
                select uuidv7(), c.tenant_id, c.id, 'a.b', '{}', '\\x00', month.start + seconds * interval '1 second'
                from consumer c join tenant t on t.id = c.tenant_id and t.name = 'busy',
                     (select date_trunc('month', now() at time zone 'UTC') at time zone 'UTC' as start) month,
                     (values (-1), (0), (1), (2)) offsets (seconds)""").update();

        Flyway.configure().dataSource(old).load().migrate();

        assertThat(jdbc.sql("""
                        select t.name || ' ' || c.messages || ' ' || (c.month = date_trunc('month', now() at time zone 'UTC')::date)
                        from message_count c join tenant t on t.id = c.tenant_id""").query(String.class).list())
                .containsExactly("busy 3 true");
    }
}
