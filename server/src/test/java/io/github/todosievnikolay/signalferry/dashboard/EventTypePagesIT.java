package io.github.todosievnikolay.signalferry.dashboard;

import static io.github.todosievnikolay.signalferry.support.Browser.PASSWORD;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.account.AccountService;
import io.github.todosievnikolay.signalferry.message.EventCatalogue;
import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.Browser;
import io.github.todosievnikolay.signalferry.support.Browser.Page;
import io.github.todosievnikolay.signalferry.support.DashboardTest;
import java.util.List;
import java.util.UUID;
import java.util.regex.MatchResult;
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The list of events: the team writes it, and customers choose from it. */
@DashboardTest
class EventTypePagesIT {

    private static final String URL = "https://example.com/hook";
    private static final String NEW = "/app/events/new";
    private static final String NEW_ENDPOINT = "/portal/endpoints/new";
    private static final Pattern CHECKED = Pattern.compile("type=\"checkbox\" name=\"eventTypes\" value=\"([^\"]+)\" checked=");

    @LocalServerPort
    private int port;
    @Autowired
    private AccountService accounts;
    @Autowired
    private EventCatalogue catalogue;
    @Autowired
    private JdbcClient jdbc;
    private UUID tenant;
    private Browser team;
    private Browser customer;
    private Api api;

    @BeforeEach
    void createAccount() {
        jdbc.sql("delete from throttle").update();
        String email = UUID.randomUUID() + "@example.com";
        tenant = accounts.signUp("Acme", email, PASSWORD).tenantId();
        team = new Browser(port).signIn(email, PASSWORD);
        api = new Api(port, team.submit("/app/keys", "/app/keys", "name", "test", "access", "every").find("<code>(sf_[^<]+)</code>"));
        api.createConsumer("shop");
        String link = Api.expect(201, api.post("/v1/consumers/shop/portal-links", "{}")).json().get("url").asString();
        customer = new Browser(port);
        assertThat(customer.get(link.substring(link.indexOf("/portal"))).location()).isEqualTo("/portal");
    }

    private void describe(String... names) {
        for (String name : names) {
            catalogue.put(tenant, name, "About " + name, null);
        }
    }

    private static List<String> checked(Page page) {
        return CHECKED.matcher(page.text()).results().map(result -> result.group(1)).toList();
    }

    private List<String> eventTypesOf(String endpointPage) {
        String id = endpointPage.substring(endpointPage.lastIndexOf('/') + 1);
        return Api.expect(200, api.get("/v1/consumers/shop/endpoints/" + id)).json().get("eventTypes").valueStream()
                .map(type -> type.asString()).toList();
    }

    @Test
    void theTeamDescribesItsEvents() {
        assertThat(team.get("/app/events").text()).contains("The list is empty, so your customers have to know the names");

        assertThat(team.submit(NEW, NEW, "name", " order.paid ", "description", "<b>Paid</b>", "example", "{\"total\": 49.90}").location())
                .isEqualTo("/app/events");
        assertThat(team.get("/app/events").text()).contains("order.paid is now in the list.", "&lt;b&gt;Paid&lt;/b&gt;",
                "&quot;type&quot;: &quot;order.paid&quot;", "&quot;total&quot;: 49.90", "href=\"/app/events/order.paid/edit\"")
                .doesNotContain("<b>Paid", "The list is empty");

        String edit = "/app/events/order.paid/edit";
        assertThat(team.get(edit).text()).contains("value=\"&lt;b&gt;Paid&lt;/b&gt;\"", "&quot;total&quot;: 49.90");
        assertThat(team.submit(edit, edit, "description", "Money is there", "example", " ").location()).isEqualTo("/app/events");
        assertThat(team.get("/app/events").text()).contains("order.paid is saved.", "Money is there").doesNotContain("<details");

        assertThat(team.submit(edit, "/app/events/order.paid/delete").location()).isEqualTo("/app/events");
        assertThat(team.get("/app/events").text()).contains("order.paid is no longer in the list.", "The list is empty");
        assertThat(team.get(edit).status()).isEqualTo(404);
        assertThat(team.submit(NEW, edit, "description", "", "example", "").status()).isEqualTo(404);
    }

    @Test
    void aMistakeIsExplainedAndNothingIsLost() {
        describe("order.paid");

        Page wrong = team.submit(NEW, NEW, "name", "order paid", "description", "x".repeat(501), "example", "{\n\"a\": oops\n}");
        assertThat(wrong.status()).isEqualTo(422);
        assertThat(wrong.text()).contains("Use letters, digits, dashes and underscores", "500 characters are the limit.",
                "This is not JSON. Look at line 2.", "value=\"order paid\"", "&quot;a&quot;: oops");
        assertThat(team.submit(NEW, NEW, "name", "order.paid", "description", "", "example", "").text())
                .contains("This event is already in the list.");
        for (String example : List.of("{} {}", "[1", "\"" + "x".repeat(10_000) + "\"", "[".repeat(500) + "]".repeat(500),
                "[".repeat(1000) + "]".repeat(1000))) {
            Page page = team.submit(NEW, NEW, "name", "a.b", "description", "", "example", example);
            assertThat(page.status()).as(example).isEqualTo(422);
            assertThat(page.text()).contains("<p class=\"error\" id=\"example-hint\">");
        }
        assertThat(catalogue.list(tenant)).extracting("name", "description").containsExactly(
                org.assertj.core.groups.Tuple.tuple("order.paid", "About order.paid"));
    }

    @Test
    void theTeamSeesWhatIsMissing() {
        String endpoint = "/app/consumers/shop/endpoints/" + api.createEndpoint("shop", URL, "order.*").id();
        team.submit(endpoint, endpoint + "/test");
        describe("order.paid");
        for (String type : List.of("order.paid", "order.sent", "order.sent", "invoice.paid")) {
            api.send("shop", type, "{\"name\":\"Alex Example\"}");
        }

        String page = team.get("/app/events").text();

        assertThat(Pattern.compile("events/new\\?name=([^\"]+)\"").matcher(page).results().map(result -> result.group(1)))
                .containsExactly("invoice.paid", "order.sent");
        // a real message is not an example: it can contain names and addresses
        assertThat(page).doesNotContain("Alex");
        assertThat(team.get(NEW + "?name=order.sent").text()).contains("value=\"order.sent\"").doesNotContain("Alex");
        assertThat(customer.get("/portal/events").text()).contains("order.paid").doesNotContain("order.sent", "invoice.paid");
    }

    @Test
    void aTestShowsWhatARealEventLooksLike() {
        String portal = "/portal/endpoints/" + api.createEndpoint("shop", URL, "order.*").id();
        assertThat(customer.get(portal).text()).contains("Send test event").doesNotContain("<select name=\"example\"");
        for (String name : List.of("order.paid", "order.sent", "invoice.paid")) {
            Api.expect(200, api.put("/v1/event-types/" + name, "{\"example\":{\"total\":49.90}}"));
        }
        describe("order.lost");

        String page = customer.get(portal).text();
        assertThat(Pattern.compile("<option value=\"([^\"]*)\">[ES]").matcher(page).results().map(result -> result.group(1)))
                .as("what this endpoint gets and what has an example").containsExactly("", "order.paid", "order.sent");
        String delivery = customer.submit(portal, portal + "/test", "example", "order.paid").location();
        assertThat(delivery).startsWith("/portal/deliveries/");
        assertThat(customer.get(delivery).text()).contains("<small>test</small>", "An invented example", "&quot;test&quot;: true",
                "&quot;total&quot;: 49.90");
        assertThat(customer.get("/portal/deliveries").text()).contains("order.paid</a><span class=\"soft\"> test</span>");

        assertThat(customer.submit(portal, portal + "/test", "example", "order.lost").location()).isEqualTo(portal);
        assertThat(customer.get(portal).text()).contains("The list of events has no example of order.lost.");
        String real = "/portal/deliveries/" + api.deliveryOf(api.send("shop", "order.sent", "{}")).get("id").asString();
        assertThat(customer.get(real).text()).contains("order.sent").doesNotContain("<small>test", "An invented example");

        // once it is not in the list any more, a test is no reason to ask for it
        catalogue.delete(tenant, "order.paid");
        assertThat(team.get("/app/events").text()).doesNotContain("events/new?name=");
    }

    @Test
    void aCustomerSeesTheListAndCannotChangeIt() {
        assertThat(customer.get("/portal").text()).doesNotContain("/portal/events");
        catalogue.put(tenant, "order.paid", "Paid", null);
        accounts.signUp("Somebody else", UUID.randomUUID() + "@example.com", PASSWORD);

        assertThat(customer.get("/portal").text()).contains("href=\"/portal/events\"");
        assertThat(customer.get("/portal/events").text()).contains("order.paid", "<span>Acme</span> can send you these events")
                .doesNotContain("/edit", "/new", "Example");
        for (String path : List.of("/new", "/order.paid/edit")) {
            assertThat(customer.get("/portal/events" + path).status()).isEqualTo(404);
        }
        for (String path : List.of("/new", "/order.paid/edit", "/order.paid/delete")) {
            assertThat(customer.submit("/portal", "/portal/events" + path, "name", "a.b", "description", "", "example", "").status())
                    .isIn(404, 405);
        }
        assertThat(catalogue.list(tenant)).hasSize(1);
    }

    @Test
    void aCustomerChoosesFromTheList() {
        assertThat(customer.get(NEW_ENDPOINT).text()).contains("Empty means every event.").doesNotContain("checkbox");
        describe("invoice.paid", "order.created", "order.paid");

        Page form = customer.get(NEW_ENDPOINT);
        assertThat(Pattern.compile("name=\"eventTypes\" value=\"([^\"]+)\"").matcher(form.text()).results().map(MatchResult::group))
                .hasSize(4);
        assertThat(form.text()).contains("About invoice.paid", "value=\"order.*\"", "value=\"every\" checked=")
                .doesNotContain("Empty means every event.", "value=\"invoice.*\"");
        assertThat(checked(form)).isEmpty();

        String endpoint = customer.submit(NEW_ENDPOINT, NEW_ENDPOINT, "url", URL, "description", "", "events", "some",
                "eventTypes", "invoice.paid", "eventTypes", "order.*").find("href=\"(/portal/endpoints/[0-9a-f-]{36})\"");
        assertThat(eventTypesOf(endpoint)).containsExactly("invoice.paid", "order.*");
        Page edit = customer.get(endpoint + "/edit");
        assertThat(edit.text()).contains("value=\"some\" checked=");
        assertThat(checked(edit)).containsExactly("invoice.paid", "order.*");

        // hidden check boxes are still sent, and must not count
        customer.submit(endpoint + "/edit", endpoint + "/edit", "url", URL, "description", "", "events", "every",
                "eventTypes", "invoice.paid");
        assertThat(eventTypesOf(endpoint)).isEmpty();
    }

    @Test
    void nobodyGetsEverythingByAccident() {
        describe("order.paid");
        String endpoint = "/portal/endpoints/" + api.createEndpoint("shop", URL, "order.paid").id();

        // without any check box, the browser does not send the field at all
        Page refused = customer.submit(endpoint + "/edit", endpoint + "/edit", "url", URL, "description", "", "events", "some");

        assertThat(refused.status()).isEqualTo(422);
        assertThat(refused.text()).contains("Choose at least one event, or every event.", "value=\"some\" checked=");
        assertThat(eventTypesOf(endpoint)).containsExactly("order.paid");
    }

    @Test
    void savingAnEndpointKeepsWhatIsNotInTheList() {
        describe("order.paid");
        String endpoint = "/portal/endpoints/" + api.createEndpoint("shop", URL, "secret.event", "order.paid", "beta.*").id();

        Page edit = customer.get(endpoint + "/edit");

        assertThat(checked(edit)).containsExactly("beta.*", "order.paid", "secret.event");
        assertThat(edit.text()).contains("Not in the list of events", "Every event of this group, also new ones");
    }
}
