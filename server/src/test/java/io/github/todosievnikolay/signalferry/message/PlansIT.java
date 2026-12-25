package io.github.todosievnikolay.signalferry.message;

import static io.github.todosievnikolay.signalferry.support.Api.expect;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.Api.Response;
import io.github.todosievnikolay.signalferry.support.ServerTest;
import io.github.todosievnikolay.signalferry.support.TestDatabase;
import io.github.todosievnikolay.signalferry.tenant.LimitService;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;
import tools.jackson.databind.JsonNode;

/** Two small plans: Free refuses the fourth message of a month, Pro accepts more than its five. */
@ServerTest
@TestPropertySource(properties = {"signalferry.dispatcher.enabled=false", "signalferry.plans-contact=plans@example.com",
        "signalferry.plans[0].id=free", "signalferry.plans[0].name=Free", "signalferry.plans[0].price=€0",
        "signalferry.plans[0].messages-per-month=3", "signalferry.plans[0].soft-limit=false",
        "signalferry.plans[0].limits.messages-per-second=1000", "signalferry.plans[0].limits.endpoints=2",
        "signalferry.plans[0].limits.payload=1KB", "signalferry.plans[0].limits.retention-days=7",
        "signalferry.plans[1].id=pro", "signalferry.plans[1].name=Pro", "signalferry.plans[1].price=€19 per month",
        "signalferry.plans[1].messages-per-month=5", "signalferry.plans[1].soft-limit=true",
        "signalferry.plans[1].limits.messages-per-second=2000", "signalferry.plans[1].limits.endpoints=20",
        "signalferry.plans[1].limits.payload=2KB", "signalferry.plans[1].limits.retention-days=40"})
class PlansIT {

    private static final String FREE = "{\"messagesPerSecond\":1000,\"endpoints\":2,\"payloadBytes\":1024,"
            + "\"retentionDays\":7,\"messagesPerMonth\":3,\"softLimit\":false,\"plan\":\"free\"}";
    private static final String PRO = "{\"messagesPerSecond\":2000,\"endpoints\":20,\"payloadBytes\":2048,"
            + "\"retentionDays\":40,\"messagesPerMonth\":5,\"softLimit\":true,\"plan\":\"pro\"}";

    @LocalServerPort
    private int port;
    @Autowired
    private JdbcClient jdbc;
    @Autowired
    private LimitService limits;
    @Autowired
    private MessageCleanup cleanup;
    private Api admin;
    private Api api;
    private UUID tenant;
    private String admins;

    @BeforeEach
    void createTenant() {
        TestDatabase.deleteTenants(jdbc);
        admin = new Api(port, Api.ADMIN_TOKEN);
        JsonNode created = expect(201, admin.post("/admin/tenants", "{\"name\":\"Acme\"}")).json();
        tenant = UUID.fromString(created.get("id").asString());
        api = new Api(port, created.get("apiKey").asString());
        api.createConsumer("shop");
        admins = "/admin/tenants/" + tenant;
    }

    private void giveMe(String plan) {
        expect(200, admin.put(admins + "/plan", "{\"plan\":\"" + plan + "\"}"));
    }

    private Response send(Map<String, String> headers) {
        return api.post("/v1/consumers/shop/messages", "{\"eventType\":\"a.b\",\"payload\":{}}", headers);
    }

    private Response send() {
        return send(Map.of());
    }

    private long counted() {
        return api.get("/v1/usage").json().get("messages").asLong();
    }

    @Test
    void everybodyStartsWithTheFirstPlanAndTheOperatorGivesAnother() {
        assertThat(api.get("/v1/limits").text()).isEqualTo(FREE);

        assertThat(expect(200, admin.put(admins + "/plan", "{\"plan\":\"pro\"}")).text()).isEqualTo(PRO);
        assertThat(api.get("/v1/limits").text()).isEqualTo(PRO);
        JsonNode logged = api.get("/v1/activity?by=OPERATOR").json().at("/data/0");
        assertThat(logged.get("action").asString()).isEqualTo("PLAN_CHANGED");
        assertThat(logged.get("detail").asString()).startsWith("plan: free → pro; messages per second: 1000 → 2000; ")
                .endsWith("messages per month: 3 → 5");

        // what the operator has set for this tenant comes before every plan
        expect(200, admin.put(admins + "/limits", "{\"endpoints\":9,\"messagesPerMonth\":70}"));
        giveMe("free");
        assertThat(api.get("/v1/limits").text())
                .isEqualTo(FREE.replace("\"endpoints\":2", "\"endpoints\":9").replace("Month\":3", "Month\":70"));

        for (String body : List.of("{\"plan\":\"gold\"}", "{\"plan\":\"\"}", "{}", "{\"plan\":null}")) {
            assertThat(admin.put(admins + "/plan", body).status()).as(body).isEqualTo(400);
        }
        assertThat(admin.put(admins + "/plan", "{\"plan\":\"gold\"}").text()).contains("the plans are free, pro");
        assertThat(api.put(admins + "/plan", "{\"plan\":\"pro\"}").status()).isEqualTo(401);
        assertThat(admin.put("/admin/tenants/" + UUID.randomUUID() + "/plan", "{\"plan\":\"pro\"}").status()).isEqualTo(404);
        assertThat(admin.put(admins + "/limits", "{\"messagesPerMonth\":0}").status()).isEqualTo(400);
    }

    @Test
    void theFourthMessageOfTheMonthIsRefused() {
        String endpoint = "/v1/consumers/shop/endpoints/" + api.createEndpoint("shop", "https://example.com/hook").id();
        String first = expect(202, send(Map.of("Idempotency-Key", "one"))).json().get("id").asString();
        expect(202, api.post(endpoint + "/test", null));
        expect(202, send());

        Response refused = send();

        assertThat(refused.status()).isEqualTo(402);
        LocalDate next = LocalDate.now(ZoneOffset.UTC).withDayOfMonth(1).plusMonths(1);
        assertThat(refused.json().get("detail").asString()).startsWith("the 3 messages of this month are used up; a larger plan")
                .contains("accepted again from 1 ", " " + next.getYear() + " (UTC)");
        assertThat(send(Map.of("Idempotency-Key", "new")).status()).isEqualTo(402);
        assertThat(api.post(endpoint + "/test", null).status()).isEqualTo(402);
        assertThat(api.get("/v1/deliveries").json().get("data")).as("what was refused is not stored").hasSize(3);
        assertThat(api.get("/v1/usage").text()).isEqualTo("{\"from\":\"" + next.minusMonths(1) + "\",\"until\":\"" + next
                + "\",\"messages\":3,\"messagesPerMonth\":3,\"softLimit\":false,\"plan\":\"free\"}");
        // a client that did not get the first answer still learns that its message is safe
        assertThat(expect(202, send(Map.of("Idempotency-Key", "one"))).json().get("id").asString()).isEqualTo(first);

        giveMe("pro");
        IntStream.range(0, 6).forEach(i -> expect(202, send()));
        assertThat(counted()).as("more than the five of the plan").isEqualTo(9);
        giveMe("free");
        await().until(() -> send().status() == 402);
    }

    @Test
    void anotherNodeHearsAboutTheLimitWithinASecond() {
        expect(202, send());
        // what the other node has stored meanwhile
        jdbc.sql("insert into message_count select :id, date_trunc('month', now() at time zone 'UTC')::date, 99, 50")
                .param("id", tenant).update();

        await().until(() -> send().status() == 402);
    }

    @Test
    void theNumberIsExactlyWhatWasStored() throws Exception {
        giveMe("pro");
        api.createEndpoint("shop", "https://example.com/hook");
        api.createEndpoint("shop", "https://example.com/other");
        String path = "/v1/consumers/shop/messages";
        List<Callable<Integer>> calls = IntStream.range(0, 300).mapToObj(i -> (Callable<Integer>) () -> switch (i % 4) {
            case 0 -> send().status();
            // every key is sent three times, often at the same moment
            case 1 -> send(Map.of("Idempotency-Key", "key-" + i / 12)).status();
            case 2 -> api.post(path, "{\"eventType\":\"a.b\",\"payload\":\"" + "x".repeat(3000) + "\"}").status();
            default -> api.post("/v1/consumers/nobody/messages", "{\"eventType\":\"a.b\",\"payload\":{}}").status();
        }).toList();

        try (ExecutorService clients = Executors.newFixedThreadPool(16)) {
            assertThat(clients.invokeAll(calls).stream().map(Future::resultNow)).containsOnly(202, 413, 404);
        }

        assertThat(counted()).isEqualTo(75 + 25)
                .isEqualTo(jdbc.sql("select count(*) from message").query(Long.class).single());
        JsonNode listed = admin.get("/admin/tenants").json().at("/data/0");
        assertThat(listed.get("messages").asLong()).isEqualTo(100);
        assertThat(listed.at("/limits/plan").asString()).isEqualTo("pro");
    }

    @Test
    void everyMonthAndEveryTenantCountsForItself() {
        jdbc.sql("""
                        insert into message_count
                        select :id, (date_trunc('month', now() at time zone 'UTC') - interval '1 month')::date, 0, 1000""")
                .param("id", tenant).update();
        Api other = Api.newTenant(port);
        other.createConsumer("shop");
        IntStream.range(0, 3).forEach(i -> other.send("shop", "a.b", "{}"));

        expect(202, send());

        assertThat(counted()).isEqualTo(1);
        assertThat(other.get("/v1/usage").json().get("messages").asLong()).isEqualTo(3);
    }

    @Test
    void thePlanDecidesHowLongMessagesAreKept() {
        Api pro = Api.newTenant(port);
        pro.createConsumer("shop");
        UUID proTenant = jdbc.sql("select id from tenant where id <> :id").param("id", tenant).query(UUID.class).single();
        expect(200, admin.put("/admin/tenants/" + proTenant + "/plan", "{\"plan\":\"pro\"}"));
        for (int days : new int[] {6, 8, 39, 41}) {
            jdbc.sql("""
                            insert into message (id, tenant_id, consumer_id, event_type, body, request_hash)
                            select uuidv7(make_interval(days => -:days)), tenant_id, id, 'a.b', :days::text, '\\x00' from consumer""")
                    .param("days", days).update();
        }

        cleanup.cleanUp();
        assertThat(kept(tenant)).containsExactly("6");
        assertThat(kept(proTenant)).containsExactly("6", "8", "39");

        // the value for this one tenant comes first here as well
        expect(200, admin.put("/admin/tenants/" + proTenant + "/limits", "{\"retentionDays\":10}"));
        cleanup.cleanUp();
        assertThat(kept(proTenant)).containsExactly("6", "8");
    }

    private List<String> kept(UUID tenantId) {
        return jdbc.sql("select body from message where tenant_id = :id order by id desc").param("id", tenantId)
                .query(String.class).list();
    }

    @Test
    void aPlanThatIsMissingInTheSettingsStopsTheStartAndHarmsNobodyMeanwhile() {
        limits.afterSingletonsInstantiated();
        jdbc.sql("update tenant set plan = 'gold'").update();

        assertThatThrownBy(limits::afterSingletonsInstantiated).isInstanceOf(IllegalStateException.class)
                .hasMessage("there are tenants with the plan gold, but signalferry.plans does not contain it");
        assertThat(api.get("/v1/limits").json().get("messagesPerMonth").isNull()).isTrue();
        IntStream.range(0, 5).forEach(i -> expect(202, send()));
    }
}
