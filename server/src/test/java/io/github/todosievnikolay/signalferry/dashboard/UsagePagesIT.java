package io.github.todosievnikolay.signalferry.dashboard;

import static io.github.todosievnikolay.signalferry.support.Browser.PASSWORD;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.account.AccountService;
import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.Browser;
import io.github.todosievnikolay.signalferry.support.DashboardTest;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

/** With the plans of a real hosted installation: Free has 50,000 messages, Pro 500,000. */
@DashboardTest
@ActiveProfiles({"hosted", "test"})
@TestPropertySource(properties = "signalferry.plans-contact=plans@example.com")
class UsagePagesIT {

    @LocalServerPort
    private int port;
    @Autowired
    private AccountService accounts;
    @Autowired
    private JdbcClient jdbc;
    private UUID tenant;
    private Browser team;
    private Api api;

    @BeforeEach
    void createAccount() {
        jdbc.sql("delete from throttle").update();
        String email = UUID.randomUUID() + "@example.com";
        tenant = accounts.signUp("Acme", email, PASSWORD).tenantId();
        team = new Browser(port).signIn(email, PASSWORD);
        api = new Api(port, team.submit("/app/keys", "/app/keys", "name", "test", "access", "every").find("<code>(sf_[^<]+)</code>"));
        api.createConsumer("shop");
    }

    private void used(int monthsAgo, int messages) {
        jdbc.sql("""
                        insert into message_count
                        select :id, (date_trunc('month', now() at time zone 'UTC') - make_interval(months => :ago))::date, 99, :messages
                        on conflict (tenant_id, month, slot) do update set messages = excluded.messages""")
                .param("id", tenant).param("ago", monthsAgo).param("messages", messages).update();
    }

    @Test
    void thePageShowsTheMonthThePlansAndEarlierMonths() {
        used(0, 12_499);
        used(1, 41_307);
        used(3, 7);
        api.createEndpoint("shop", "https://example.com/hook");
        api.send("shop", "a.b", "{}");

        String page = team.get("/app/usage").text();

        assertThat(page).contains("<strong>12,500</strong>", "of 50,000 messages in ", "class=\"good\" width=\"25%\"",
                "25% used. Counting starts again on 1 ", "10 per second, up to 100 at once", "1 of 50 used",
                "<strong>Free</strong> (yours)", "€19 per month", "refused with 402", "still accepted",
                "href=\"mailto:plans@example.com\"", "Earlier months", ">41,307<", ">7<").doesNotContain("Pro</strong> (yours)");
        assertThat(team.get("/app").text()).contains("12,500 of 50,000 messages</a> used in ").doesNotContain("See what you can do");
        assertThat(team.get("/app/account").text()).contains("href=\"/app/usage\"");
        assertThat(team.get("/app/keys").text()).contains("href=\"/app/usage\"");
    }

    @Test
    void everybodyIsWarnedBeforeAndWhenNothingIsLeft() {
        api.createEndpoint("shop", "https://example.com/hook");
        api.send("shop", "a.b", "{}");
        used(0, 39_999);
        assertThat(team.get("/app").text()).contains("You have used 80% of the 50,000 messages of this month.", "See what you can do");
        assertThat(team.get("/app/usage").text()).contains("class=\"waiting\" width=\"80%\"");

        used(0, 60_000);
        for (String path : new String[] {"/app", "/app/usage"}) {
            assertThat(team.get(path).text()).contains("are used up. <strong>New ones are refused</strong> until 1 ");
        }
        assertThat(team.get("/app/usage").text()).contains("class=\"bad\" width=\"100%\"");

        Api.expect(200, new Api(port, Api.ADMIN_TOKEN).put("/admin/tenants/" + tenant + "/plan", "{\"plan\":\"pro\"}"));
        used(0, 600_000);
        assertThat(team.get("/app").text()).contains("600,001 of 500,000 messages").doesNotContain("refused", "See what you can do");
        assertThat(team.get("/app/usage").text()).contains("You have sent more than your plan includes. Nothing is refused.",
                "class=\"waiting\" width=\"100%\"", "Pro</strong> (yours)").doesNotContain("New ones are refused");
    }

    @Test
    void aCustomerDoesNotHearAboutThePlanOfTheCompany() {
        String path = "/endpoints/" + api.createEndpoint("shop", "https://example.com/hook").id();
        String link = Api.expect(201, api.post("/v1/consumers/shop/portal-links", "{}")).json().get("url").asString();
        Browser customer = new Browser(port);
        customer.get(link.substring(link.indexOf("/portal")));
        used(0, 50_000);

        assertThat(customer.submit("/portal" + path, "/portal" + path + "/test").location()).isEqualTo("/portal" + path);
        assertThat(customer.get("/portal" + path).text()).contains("Nothing can be sent at the moment. Please tell Acme.")
                .doesNotContain("50,000", "plan");
        assertThat(customer.get("/portal/usage").status()).isEqualTo(404);
        assertThat(customer.get("/app/usage").asksToSignIn()).isTrue();

        String mine = "/app/consumers/shop" + path;
        team.submit(mine, mine + "/test");
        assertThat(team.get(mine).text()).contains("The 50,000 messages of this month are used up; a larger plan helps at once");
    }
}
