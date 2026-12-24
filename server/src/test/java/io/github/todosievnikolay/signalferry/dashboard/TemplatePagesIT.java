package io.github.todosievnikolay.signalferry.dashboard;

import static io.github.todosievnikolay.signalferry.support.Browser.PASSWORD;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.account.AccountService;
import io.github.todosievnikolay.signalferry.message.EventCatalogue;
import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.Browser;
import io.github.todosievnikolay.signalferry.support.Browser.Page;
import io.github.todosievnikolay.signalferry.support.DashboardTest;
import java.time.Instant;
import java.time.ZoneOffset;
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

/** The page where a team or a customer writes a template, and what the other pages say about it. */
@DashboardTest
class TemplatePagesIT {

    private static final String SLACK = "https://hooks.slack.com/services/T0/B0/x";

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

    private String endpoint(String url, String... types) {
        return "/endpoints/" + api.createEndpoint("shop", url, types).id();
    }

    private static String typed(Page page) {
        return HtmlUtils.htmlUnescape(page.find("(?s)<textarea[^>]*>(.*?)</textarea>"));
    }

    /** What the receiver would get, without the line breaks of the page. */
    private String made(Page page) {
        return json.readTree(HtmlUtils.htmlUnescape(page.find("(?s)aria-label=\"What the receiver gets\"><code>(.*?)</code>"))).toString();
    }

    private static List<String> samples(Page page) {
        return Pattern.compile("<option value=\"([^\"]+)\"").matcher(page.text()).results().map(result -> result.group(1)).toList();
    }

    @Test
    void aCustomerWritesATemplateForItsEndpoint() {
        String endpoint = "/portal" + endpoint("https://example.com/hook");
        String page = endpoint + "/template";
        assertThat(customer.get(endpoint).text()).contains("the event as it is", "href=\"" + page + "\"").doesNotContain("does not understand");
        assertThat(typed(customer.get(page))).isEmpty();
        assertThat(customer.get(page).text()).contains("The event as it is.", "This is a test event from SignalFerry.");

        String template = "{\n  \"text\": \"<b>{{ data.message }}</b>\"\n}";
        Page saved = customer.submit(page, page, "template", " " + template.replace("\n", "\r\n") + "\r\n");

        assertThat(saved.location()).isEqualTo(endpoint);
        assertThat(customer.get(endpoint).text()).contains("The template is saved.", "made by a template");
        assertThat(typed(customer.get(page))).as("line breaks stay").isEqualTo(template);
        assertThat(made(customer.get(page))).isEqualTo("{\"text\":\"<b>This is a test event from SignalFerry.</b>\"}");
        assertThat(customer.submit(page, page, "template", " \n ").location()).isEqualTo(endpoint);
        assertThat(customer.get(endpoint).text()).contains("Events are sent as they are.", "the event as it is");
    }

    @Test
    void thePreviewUsesTheChosenEventAndSavesNothing() {
        catalogue.put(tenant, "order.paid", "", json.readTree("{\"id\":17,\"total\":49.90}"));
        catalogue.put(tenant, "invoice.paid", "", json.readTree("{\"id\":18}"));
        catalogue.put(tenant, "order.sent", "", null);
        String endpoint = "/app/consumers/shop" + endpoint("https://example.com/hook", "order.*");
        String page = endpoint + "/template";
        String preview = page + "/preview";
        String template = "[\"{{ data.id }}\", \"{{ data.nmae }}\", \"{{ id }}\"]";

        assertThat(samples(team.get(page))).containsExactly("example:order.paid", "test");
        UUID message = api.send("shop", "order.sent", "{\"id\":19}");
        api.post("/v1/consumers/shop/endpoints/" + endpoint.substring(endpoint.lastIndexOf('/') + 1) + "/test", null);
        assertThat(samples(team.get(page))).as("a test is not the latest event").containsExactly("latest", "example:order.paid", "test");

        Page latest = team.submit(page, preview, "template", template, "event", "latest");
        assertThat(latest.status()).isEqualTo(200);
        assertThat(typed(latest)).isEqualTo(template);
        assertThat(made(latest)).isEqualTo("[19,null,\"" + message + "\"]");
        assertThat(latest.text()).contains("This event has no <code>data.nmae</code>", "Latest event: order.sent", "&#39;unknown&#39;");
        assertThat(made(team.submit(page, preview, "template", template, "event", "example:order.paid"))).startsWith("[17,");
        assertThat(made(team.submit(page, preview, "template", template, "event", "example:gone"))).startsWith("[19,");
        assertThat(team.get(endpoint).text()).contains("the event as it is");
    }

    @Test
    void aMistakeIsExplainedAndNothingIsLost() {
        String page = "/portal" + endpoint("https://example.com/hook") + "/template";

        for (String action : List.of(page, page + "/preview")) {
            Page wrong = customer.submit(page, action, "template", "{\n\"text\": \"{{ order.id }}\"}", "event", "test");
            assertThat(wrong.status()).isEqualTo(action.equals(page) ? 422 : 200);
            assertThat(typed(wrong)).isEqualTo("{\n\"text\": \"{{ order.id }}\"}");
            assertThat(HtmlUtils.htmlUnescape(wrong.text())).contains(
                    "\"{{ order.id }}\" is not understood: a path starts with data, type, timestamp, id or test.",
                    "Nothing yet, because the template has a mistake.");
        }
        assertThat(customer.submit(page, page, "template", "{\n\n\"a\": }").text()).contains("The template is not JSON; look at line 3.");
        assertThat(typed(customer.get(page))).isEmpty();
    }

    @Test
    void slackGetsAStart() {
        catalogue.put(tenant, "order.paid", "", json.readTree("{\"id\":17}"));
        String endpoint = "/portal" + endpoint(SLACK);
        String page = endpoint + "/template";
        assertThat(customer.get(endpoint).text()).contains("<strong>Slack</strong> does not understand the usual body");

        Page suggested = customer.get(page);
        assertThat(suggested.text()).contains("<strong>Slack</strong> does not understand");
        assertThat(json.readTree(made(suggested)).at("/blocks/0/text/text").asString()).isEqualTo("order.paid\nid: 17");
        assertThat(typed(customer.submit(page, page + "/preview", "template", "old", "event", "test", "start", "DISCORD")))
                .startsWith("{\n  \"content\": \"{{ type }}\\nmessage: {{ data.message }}\"");

        customer.submit(page, page, "template", typed(suggested));
        assertThat(customer.get(endpoint).text()).doesNotContain("does not understand");
        assertThat(customer.get(page).text()).doesNotContain("does not understand");
    }

    @Test
    void aTemplateFromTheApiIsShownInSeveralLines() {
        String page = "/portal" + endpoint("https://example.com/hook") + "/template";
        Api.expect(200, api.patch(page.replace("/portal", "/v1/consumers/shop").replace("/template", ""), "{\"template\":{\"n\":1.50}}"));

        assertThat(typed(customer.get(page))).isEqualToNormalizingNewlines("{\n  \"n\": 1.50\n}");
    }

    /** The dispatcher is off, so the attempts are written by hand. */
    @Test
    void aDeliveryShowsWhatTheTemplateMakesOfTheEvent() {
        String endpoint = "/portal" + endpoint("https://example.com/hook");
        String page = endpoint + "/template";
        UUID message = api.send("shop", "order.paid", "{\"id\":17}");
        String delivery = "/portal/deliveries/" + api.deliveryOf(message).get("id").asString();
        assertThat(customer.get(delivery).text()).contains("&quot;type&quot;: &quot;order.paid&quot;").doesNotContain("Made by the", "had a template");

        customer.submit(page, page, "template", "{\"text\": \"Order {{ data.id }}\"}");
        assertThat(customer.get(delivery).text()).contains("&quot;text&quot;: &quot;Order 17&quot;", "Made by the <a href=\"" + page + "\">template</a> of the endpoint.",
                "The event itself", "&quot;type&quot;: &quot;order.paid&quot;").doesNotContain("It was changed");

        attempt(delivery, Instant.now().minusSeconds(60));
        assertThat(customer.get(delivery).text()).contains("It was changed after the last attempt");
        customer.submit(page, page, "template", "");
        assertThat(customer.get(delivery).text()).contains("The endpoint had a template at the last attempt").doesNotContain("Made by the");
        attempt(delivery, Instant.now().plusSeconds(60));
        assertThat(customer.get(delivery).text()).doesNotContain("had a template at the last attempt");
    }

    private void attempt(String delivery, Instant time) {
        jdbc.sql("""
                        insert into delivery_attempt (id, delivery_id, number, outcome, error, duration_ms, started_at)
                        select gen_random_uuid(), :id, coalesce(max(number), 0) + 1, 'TIMEOUT', 'no answer', 5, :time
                        from delivery_attempt where delivery_id = :id""")
                .param("id", UUID.fromString(delivery.substring(delivery.lastIndexOf('/') + 1)))
                .param("time", time.atOffset(ZoneOffset.UTC)).update();
    }

    @Test
    void aDeliverySaysThatItsTemplateFails() {
        String endpoint = "/portal" + endpoint("https://example.com/hook");
        String page = endpoint + "/template";
        customer.submit(page, page, "template", "[" + "\"{{ data }}\",".repeat(10) + "1]");
        UUID message = api.send("shop", "order.paid", "\"" + "x".repeat(15_000) + "\"");

        assertThat(customer.get("/portal/deliveries/" + api.deliveryOf(message).get("id").asString()).text())
                .containsPattern("Nothing can be sent. The template makes more than \\d+ KB of this event.").contains("The event itself");
        assertThat(customer.submit(page, page + "/preview", "template", "[" + "\"{{ data }}\",".repeat(10) + "1]").text())
                .containsPattern("The template makes more than \\d+ KB of this event.");
    }

    @Test
    void nobodyReachesTheEndpointOfSomebodyElse() {
        api.createConsumer("other");
        UUID foreign = api.createEndpoint("other", SLACK).id();
        String own = "/portal" + endpoint(SLACK) + "/template";
        String page = "/portal/endpoints/" + foreign + "/template";

        assertThat(customer.get(page).status()).isEqualTo(404);
        assertThat(customer.submit(own, page, "template", "{}").status()).isEqualTo(404);
        assertThat(customer.submit(own, page + "/preview", "template", "{}").status()).isEqualTo(404);
        assertThat(new Browser(port).get("/app/consumers/other/endpoints/" + foreign + "/template").asksToSignIn()).isTrue();
        assertThat(api.get("/v1/consumers/other/endpoints/" + foreign).json().get("template").isNull()).isTrue();
    }
}
