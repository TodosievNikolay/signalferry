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
import java.util.regex.Pattern;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.util.HtmlUtils;
import tools.jackson.databind.json.JsonMapper;

/** The page where a team or a customer chooses events by their content. */
@DashboardTest
class ConditionPagesIT {

    @LocalServerPort
    private int port;
    @Autowired
    private AccountService accounts;
    @Autowired
    private EventCatalogue catalogue;
    @Autowired
    private JdbcClient jdbc;
    @Autowired
    private JsonMapper json;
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

    private String endpoint(String... types) {
        return "/endpoints/" + api.createEndpoint("shop", "https://example.com/hook", types).id();
    }

    /** The lines of the form: field, operator and values. */
    private static List<String> rows(Page page) {
        return Pattern.compile("(?s)name=\"field\".*?value=\"([^\"]*)\".*?<option value=\"([A-Z_]+)\" selected.*?name=\"values\".*?value=\"([^\"]*)\"")
                .matcher(page.text()).results()
                .map(row -> HtmlUtils.htmlUnescape(row.group(1) + "|" + row.group(2) + "|" + row.group(3))).toList();
    }

    /** What is said about the events: the type and why it is not sent. */
    private static List<String> results(Page page) {
        return Pattern.compile("(?s)<tr>\\s*<td><span class=\"code-text\">([^<]+)</span>.*?<td>.*?<span>(Sent|Not sent)</span></span>(?:\\s*<span class=\"soft under\">([^<]*)</span>)?")
                .matcher(page.text()).results()
                .map(row -> row.group(1) + ": " + row.group(2) + (row.group(3) == null ? "" : ", " + HtmlUtils.htmlUnescape(row.group(3)))).toList();
    }

    @Test
    void aCustomerChoosesEventsByTheirContent() {
        String endpoint = "/portal" + endpoint();
        String page = endpoint + "/conditions";
        assertThat(customer.get(endpoint).text()).contains("href=\"" + page + "\"", "choose events by their content");
        assertThat(rows(customer.get(page))).containsExactly("|EQUALS|");
        assertThat(customer.get(page).text()).contains("There has not been an event for this endpoint yet.");

        Page saved = customer.submit(page, page, "field", " data.country ", "operator", "EQUALS", "values", "PL, \"a, <b>\"",
                "field", "", "operator", "EQUALS", "values", "", "field", "data.total", "operator", "AT_LEAST", "values", "100");

        assertThat(saved.location()).isEqualTo(endpoint);
        assertThat(customer.get(endpoint).text()).contains("The conditions are saved.", "data.country is PL or a, &lt;b&gt;", "data.total is at least 100", "change them");
        assertThat(rows(customer.get(page))).containsExactly("data.country|EQUALS|PL, \"a, <b>\"", "data.total|AT_LEAST|100");
        assertThat(customer.get("/portal").text()).contains(", with 2 conditions");
        assertThat(customer.submit(page, page, "field", "", "operator", "EQUALS", "values", "").location()).isEqualTo(endpoint);
        assertThat(customer.get(endpoint).text()).contains("The content of an event does not matter any more.").doesNotContain("data.country");
    }

    @Test
    void thePreviewShowsWhatWouldHappenWithRealEventsAndSavesNothing() {
        catalogue.put(tenant, "order.sent", "", json.readTree("{\"country\":\"FR\",\"parcel\":{\"weight\":2}}"));
        catalogue.put(tenant, "order.paid", "", json.readTree("{\"country\":\"IT\"}"));
        catalogue.put(tenant, "invoice.paid", "", json.readTree("{\"country\":\"PL\"}"));
        String endpoint = "/app/consumers/shop" + endpoint("order.*");
        String page = endpoint + "/conditions";
        api.send("shop", "order.paid", "{\"country\":\"PL\"}");
        UUID german = api.send("shop", "order.paid", "{\"country\":\"DE\",\"first name\":\"Zoë\"}");
        api.send("shop", "invoice.paid", "{\"country\":\"PL\"}");
        api.post("/v1/consumers/shop" + endpoint.substring(endpoint.indexOf("/endpoints")) + "/test", null);

        Page first = team.get(page);
        assertThat(results(first)).as("neither the test nor other types, and no example of something that has happened")
                .containsExactly("order.paid: Sent", "order.paid: Sent", "order.sent: Sent");
        assertThat(first.text()).contains("<option value=\"data.country\">", "<option value=\"data.parcel.weight\">",
                "<option value=\"data.&#39;first name&#39;\">", "&quot;country&quot;: &quot;DE&quot;");

        Page tried = team.submit(page, page + "/preview", "field", "data.country", "operator", "EQUALS", "values", "PL", "event", "example:order.sent");
        assertThat(tried.status()).isEqualTo(200);
        assertThat(results(tried)).containsExactly("order.paid: Not sent, data.country is DE", "order.paid: Sent", "order.sent: Not sent, data.country is FR");
        assertThat(tried.text()).contains("&quot;weight&quot;: 2").doesNotContain("&quot;country&quot;: &quot;DE&quot;");
        assertThat(team.submit(page, page + "/preview", "field", "data.country", "operator", "MISSING", "values", "PL", "event", german.toString()).text())
                .contains("&quot;country&quot;: &quot;DE&quot;");
        assertThat(team.get(endpoint).text()).contains("choose events by their content");
    }

    @Test
    void linesAreAddedAndRemovedWithoutJavaScriptToo() {
        String page = "/portal" + endpoint() + "/conditions";
        String[] two = {"field", "data.a", "operator", "EXISTS", "values", "", "field", "data.b", "operator", "CONTAINS", "values", "x"};

        assertThat(rows(customer.submit(page, page + "/preview", append(two, "add", ""))))
                .containsExactly("data.a|EXISTS|", "data.b|CONTAINS|x", "|EQUALS|");
        assertThat(rows(customer.submit(page, page + "/preview", append(two, "remove", "0")))).containsExactly("data.b|CONTAINS|x");
        assertThat(rows(customer.submit(page, page + "/preview", append(two, "remove", "7")))).hasSize(2);
    }

    private static String[] append(String[] fields, String name, String value) {
        String[] all = java.util.Arrays.copyOf(fields, fields.length + 2);
        all[fields.length] = name;
        all[fields.length + 1] = value;
        return all;
    }

    @Test
    void aMistakeIsExplainedAndNothingIsLost() {
        catalogue.put(tenant, "order.paid", "", json.readTree("{\"id\":17}"));
        String page = "/portal" + endpoint() + "/conditions";

        for (String action : List.of(page, page + "/preview")) {
            Page wrong = customer.submit(page, action, "field", "data.total", "operator", "AT_LEAST", "values", "many");
            assertThat(wrong.status()).isEqualTo(action.equals(page) ? 422 : 200);
            assertThat(rows(wrong)).containsExactly("data.total|AT_LEAST|many");
            assertThat(HtmlUtils.htmlUnescape(wrong.text())).contains("\"many\" in the condition for data.total is not a number.",
                    "Nothing yet, because there is a mistake in the conditions.");
        }
        assertThat(rows(customer.get(page))).containsExactly("|EQUALS|");
    }
}
