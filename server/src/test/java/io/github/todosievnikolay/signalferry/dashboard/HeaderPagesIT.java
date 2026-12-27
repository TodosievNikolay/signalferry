package io.github.todosievnikolay.signalferry.dashboard;

import static io.github.todosievnikolay.signalferry.support.Browser.PASSWORD;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.account.AccountService;
import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.Browser;
import io.github.todosievnikolay.signalferry.support.Browser.Page;
import io.github.todosievnikolay.signalferry.support.DashboardTest;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import tools.jackson.databind.JsonNode;

/** The page where a team or a customer gives an endpoint headers, and what the other pages say about them. */
@DashboardTest
class HeaderPagesIT {

    @LocalServerPort
    private int port;
    @Autowired
    private AccountService accounts;
    @Autowired
    private JdbcClient jdbc;
    private Browser team;
    private Browser customer;
    private Api api;
    private UUID id;

    @BeforeEach
    void createAccount() {
        jdbc.sql("delete from throttle").update();
        String email = UUID.randomUUID() + "@example.com";
        accounts.signUp("Acme", email, PASSWORD);
        team = new Browser(port).signIn(email, PASSWORD);
        api = new Api(port, team.submit("/app/keys", "/app/keys", "name", "test", "access", "every").find("<code>(sf_[^<]+)</code>"));
        api.createConsumer("shop");
        id = api.createEndpoint("shop", "https://example.com/hook").id();
        String link = Api.expect(201, api.post("/v1/consumers/shop/portal-links", "{}")).json().get("url").asString();
        customer = new Browser(port);
        assertThat(customer.get(link.substring(link.indexOf("/portal"))).location()).isEqualTo("/portal");
    }

    private JsonNode endpoint() {
        return api.get("/v1/consumers/shop/endpoints/" + id).json();
    }

    private List<String> names() {
        return endpoint().get("headerNames").valueStream().map(JsonNode::asString).toList();
    }

    @Test
    void aCustomerAddsReplacesAndRemovesAHeader() {
        String endpoint = "/portal/endpoints/" + id;
        String page = endpoint + "/headers";
        assertThat(customer.get(endpoint).text()).contains("only the signature", "href=\"" + page + "\"");
        assertThat(customer.get(page).text()).contains("None yet.");

        assertThat(customer.submit(page, page, "name", " Authorization ", "value", " Bearer very-secret\n").location()).isEqualTo(endpoint);

        assertThat(customer.get(endpoint).text()).contains("The header Authorization is saved.", ">Authorization</span>", "change them");
        assertThat(customer.submit(page, page, "name", "X-Shop", "value", "<b>42</b>").location()).isEqualTo(endpoint);
        assertThat(customer.submit(page, page, "name", "authorization", "value", "Bearer other-secret").location()).isEqualTo(endpoint);
        assertThat(names()).containsExactly("authorization", "X-Shop");
        String team = this.team.get("/app/consumers/shop/endpoints/" + id).text() + this.team.get("/app/activity").text();
        assertThat(customer.get(page).text() + customer.get(endpoint).text() + team).contains("authorization, X-Shop", "new value of Authorization")
                .doesNotContain("very-secret", "other-secret", "42&lt;");

        assertThat(customer.submit(page, page + "/remove", "name", "authorization").location()).isEqualTo(page);
        assertThat(customer.get(page).text()).contains("The header authorization is removed.", "X-Shop");
        assertThat(names()).containsExactly("X-Shop");
    }

    @Test
    void aMistakeDoesNotCostWhatSomebodyHasTyped() {
        String page = "/app/consumers/shop/endpoints/" + id + "/headers";

        Page refused = team.submit(page, page, "name", "X Key", "value", "Bearer \"very\" secret");

        assertThat(refused.status()).isEqualTo(422);
        assertThat(refused.text()).contains("The name of a header consists of letters", "value=\"X Key\"", "value=\"Bearer &quot;very&quot; secret\"");
        assertThat(team.submit(page, page, "name", "Host", "value", "internal").text()).contains("SignalFerry sets the header Host itself.");
        assertThat(names()).isEmpty();
    }

    @Test
    void anotherUrlGetsNoneOfTheHeaders() {
        String endpoint = "/app/consumers/shop/endpoints/" + id;
        assertThat(team.get(endpoint + "/edit").text()).doesNotContain("With a new URL");
        team.submit(endpoint + "/headers", endpoint + "/headers", "name", "Authorization", "value", "Bearer very-secret");
        assertThat(team.get(endpoint).text()).contains("The header Authorization is saved.");
        assertThat(team.get(endpoint + "/edit").text()).contains("With a new URL, these headers are removed");

        team.submit(endpoint + "/edit", endpoint + "/edit", "url", "https://example.com/hook", "description", "Till", "eventTypes", "");
        assertThat(names()).containsExactly("Authorization");
        assertThat(team.get(endpoint).text()).contains("Changes saved.").doesNotContain("add them again");

        team.submit(endpoint + "/edit", endpoint + "/edit", "url", "https://example.org/hook", "description", "Till", "eventTypes", "");
        assertThat(names()).isEmpty();
        assertThat(endpoint().get("url").asString()).isEqualTo("https://example.org/hook");
        assertThat(team.get(endpoint).text()).contains("If the new server wants to see headers too, add them again.");
    }
}
