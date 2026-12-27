package io.github.todosievnikolay.signalferry.portal;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.account.AccountService;
import io.github.todosievnikolay.signalferry.account.Member;
import io.github.todosievnikolay.signalferry.account.Throttle;
import io.github.todosievnikolay.signalferry.consumer.ConsumerService;
import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.Browser;
import io.github.todosievnikolay.signalferry.support.Browser.Page;
import io.github.todosievnikolay.signalferry.support.DashboardTest;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** The portal is open to people whom nobody here knows, so most of these tests are about what must not work. */
@DashboardTest
class PortalIT {

    private static final String URL = "https://example.com/hook";
    private static final String ENDED = "/portal/ended";

    @LocalServerPort
    private int port;
    @Autowired
    private AccountService accounts;
    @Autowired
    private ConsumerService consumers;
    @Autowired
    private PortalAccess access;
    @Autowired
    private PortalProperties properties;
    @Autowired
    private JdbcClient jdbc;
    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping mappings;
    private Member member;
    private Browser team;
    private Api api;
    private Browser customer;

    @BeforeEach
    void createShop() {
        jdbc.sql("delete from throttle").update();
        String email = UUID.randomUUID() + "@example.com";
        member = accounts.signUp("Acme", email, Browser.PASSWORD);
        team = new Browser(port).signIn(email, Browser.PASSWORD);
        api = new Api(port, team.submit("/app/keys", "/app/keys", "name", "test", "access", "every").find("<code>(sf_[^<]+)</code>"));
        Api.expect(200, api.put("/v1/consumers/shop-1", "{\"name\":\"First shop\"}"));
        Api.expect(200, api.put("/v1/consumers/shop-2", "{\"name\":\"Second shop\"}"));
        customer = enter(link("shop-1", "{}"));
    }

    private String link(String consumer, String body) {
        String url = Api.expect(201, api.post("/v1/consumers/" + consumer + "/portal-links", body)).json().get("url").asString();
        assertThat(url).startsWith("http://localhost:8086/portal/open/");
        return url.substring("http://localhost:8086".length());
    }

    private Browser enter(String link) {
        Browser browser = new Browser(port);
        assertThat(browser.get(link).location()).isEqualTo("/portal");
        return browser;
    }

    private String deliveryId(UUID message) {
        return api.deliveryOf(message).get("id").asString();
    }

    /** All pages or all actions of the portal that exist, so a new one cannot be forgotten in these tests. */
    private Set<String> paths(RequestMethod method) {
        return mappings.getHandlerMethods().keySet().stream()
                .filter(mapping -> mapping.getMethodsCondition().getMethods().equals(Set.of(method)))
                .flatMap(mapping -> mapping.getPatternValues().stream()).filter(path -> path.startsWith("/portal"))
                .collect(Collectors.toSet());
    }

    private static String fill(String path, UUID endpoint, String delivery) {
        return path.replace("/endpoints/{id}", "/endpoints/" + endpoint).replace("/deliveries/{id}", "/deliveries/" + delivery);
    }

    @Test
    void aCustomerLooksAfterItsOwnEndpoints() {
        assertThat(customer.get("/portal").text()).contains("First shop", "You have no endpoints yet");

        Page created = customer.submit("/portal/endpoints/new", "/portal/endpoints/new", "url", URL, "description", "Till", "eventTypes", "order.*");
        assertThat(created.text()).contains("really comes from <span>Acme</span>").containsPattern("<code>whsec_[^<]+</code>");
        String endpoint = created.find("href=\"(/portal/endpoints/[0-9a-f-]{36})\"");

        assertThat(customer.get("/portal").text()).contains(URL, "Till", "href=\"" + endpoint + "\"");
        assertThat(customer.submit(endpoint + "/edit", endpoint + "/edit", "url", URL, "description", "New till", "eventTypes", "").location()).isEqualTo(endpoint);
        assertThat(customer.submit(endpoint, endpoint + "/pause").location()).isEqualTo(endpoint);
        assertThat(customer.get(endpoint).text()).contains("The endpoint is paused.", "New till", "Paused");
        assertThat(customer.submit(endpoint, endpoint + "/activate").location()).isEqualTo(endpoint);
        assertThat(customer.submit(endpoint, endpoint + "/replay", "hours", "24").location()).isEqualTo(endpoint);
        assertThat(customer.submit(endpoint, endpoint + "/rotate-secret", "hours", "24").text()).contains("New signing secret");

        String delivery = customer.submit(endpoint, endpoint + "/test").location();
        assertThat(delivery).startsWith("/portal/deliveries/");
        assertThat(customer.get("/portal/deliveries").text()).contains("href=\"" + delivery + "\"", "href=\"" + endpoint + "\"");
        assertThat(customer.submit(delivery, delivery + "/retry").location()).isEqualTo(delivery);

        // the team sees the same endpoint
        assertThat(team.get("/app/consumers/shop-1").text()).contains("New till");
        assertThat(customer.submit(endpoint, endpoint + "/delete").location()).isEqualTo("/portal");
        assertThat(customer.get("/portal").text()).contains("Endpoint deleted.").doesNotContain("New till");
    }

    @Test
    void nobodySeesOrChangesTheDataOfAnotherCustomer() {
        UUID endpoint = api.createEndpoint("shop-2", URL + "/second", "private.*").id();
        String delivery = deliveryId(api.send("shop-2", "private.event", "{\"secret\":\"plan\"}"));
        Set<String> pages = paths(RequestMethod.GET);
        Set<String> actions = paths(RequestMethod.POST);
        assertThat(pages).contains("/portal", "/portal/endpoints/{id}", "/portal/endpoints/{id}/edit", "/portal/deliveries",
                "/portal/deliveries/{id}");
        assertThat(actions).hasSizeGreaterThanOrEqualTo(10).contains("/portal/endpoints/{id}/delete", "/portal/deliveries/{id}/retry");

        assertThat(pages).filteredOn(path -> path.contains("{id}")).allSatisfy(path ->
                assertThat(customer.get(fill(path, endpoint, delivery)).status()).isEqualTo(404));
        assertThat(actions).filteredOn(path -> path.contains("{id}")).allSatisfy(path ->
                assertThat(customer.submit("/portal", fill(path, endpoint, delivery), "hours", "24", "url", URL, "description", "",
                        "eventTypes", "", "template", "{}", "name", "X-Key", "value", "a").status()).isEqualTo(404));
        for (String path : List.of("/portal", "/portal/deliveries", "/portal/deliveries?consumer=shop-2",
                "/portal/deliveries?endpoint=" + endpoint, "/portal/deliveries?status=PENDING&consumer=shop-2")) {
            assertThat(customer.get(path).text()).as(path).doesNotContain("private.event", URL, "shop-2", "Second shop");
        }

        Browser second = enter(link("shop-2", "{}"));
        assertThat(second.get("/portal/endpoints/" + endpoint).text()).contains("Active", URL + "/second", "private.event");
        assertThat(second.get("/portal/deliveries/" + delivery).text()).contains("plan");
    }

    @Test
    void thePortalNamesOnlyTheCompany() {
        UUID endpoint = api.createEndpoint("shop-1", URL).id();
        String delivery = deliveryId(api.send("shop-1", "order.created", "{\"total\":1}"));

        assertThat(paths(RequestMethod.GET)).filteredOn(path -> !path.contains("{token}") && !path.equals("/portal/**"))
                .allSatisfy(path -> {
            Page page = customer.get(fill(path, endpoint, delivery));
            assertThat(page.status()).isEqualTo(path.equals(ENDED) ? 410 : 200);
            assertThat(page.text()).contains("</html>").doesNotContain("SignalFerry", "shop-1", "\"/app", "th:")
                    // a text that Thymeleaf has not found
                    .doesNotContainPattern("\\?\\?\\S")
                    // the content security policy would block them
                    .doesNotContainPattern("<script(?![^>]* src=)|<style|\\s(style|on\\w+)=\"");
            assertThat(page.raw().headers().firstValue("Content-Security-Policy")).hasValueSatisfying(
                    policy -> assertThat(policy).contains("default-src 'none'", "frame-ancestors 'none'"));
        });
        for (String path : List.of("/portal/nothing", "/portal/deliveries/no-uuid", "/portal/endpoints/" + UUID.randomUUID())) {
            Page page = customer.get(path);
            assertThat(page.status()).as(path).isEqualTo(404);
            assertThat(page.text()).as(path).contains("Nothing here", "Go to the endpoints").doesNotContain("SignalFerry", "href=\"/app\"");
        }
    }

    @Test
    void thePortalAndTheDashboardDoNotAcceptEachOther() {
        assertThat(customer.get("/app").asksToSignIn()).isTrue();
        assertThat(customer.get("/v1/consumers").status()).isEqualTo(401);
        assertThat(team.get("/portal").location()).isEqualTo(ENDED);
        assertThat(api.get("/portal").raw().headers().firstValue("Location")).as("with an API key").hasValueSatisfying(
                location -> assertThat(location).endsWith(ENDED));

        // a member of the team who tries the portal stays signed in
        assertThat(team.get(link("shop-1", "{}")).location()).isEqualTo("/portal");
        assertThat(team.get("/portal").text()).contains("First shop");
        assertThat(team.get("/app").status()).isEqualTo(200);
        assertThat(team.submit("/portal", "/portal/leave").location()).isEqualTo(ENDED + "?left");
        assertThat(team.get(ENDED + "?left").text()).contains("You are signed out");
        assertThat(team.get("/portal").location()).isEqualTo(ENDED);
        assertThat(team.get("/app").status()).isEqualTo(200);
    }

    @Test
    void aLinkIsNoCookieAndACookieIsNoLink() {
        String link = link("shop-1", "{}");
        Browser thief = new Browser(port);
        thief.cookies().put("SF_PORTAL", link.substring(link.lastIndexOf('/') + 1));

        assertThat(thief.get("/portal").location()).isEqualTo(ENDED);
        assertThat(new Browser(port).get("/portal/open/" + customer.cookies().get("SF_PORTAL")).location()).isEqualTo(ENDED);
        assertThat(jdbc.sql("select count(*) from portal_access where position(convert_to(:token, 'UTF8') in token_hash) > 0")
                .param("token", customer.cookies().get("SF_PORTAL")).query(Integer.class).single()).isZero();
    }

    @Test
    void theCookieIsOnlyForThePortal() {
        Page page = new Browser(port).get(link("shop-1", "{}"));

        assertThat(page.raw().headers().allValues("Set-Cookie")).filteredOn(cookie -> cookie.startsWith("SF_PORTAL=")).singleElement()
                .asString().contains("Path=/portal", "HttpOnly", "SameSite=Lax").doesNotContain("Max-Age", "Expires");
        assertThat(page.raw().headers().firstValue("Cache-Control")).hasValueSatisfying(value -> assertThat(value).contains("no-store"));
        assertThat(page.raw().headers().firstValue("Referrer-Policy")).hasValue("no-referrer");
    }

    @Test
    void linksAndSessionsEnd() {
        String link = link("shop-1", "{\"validMinutes\":60}");
        // a preview in a chat opens it first
        enter(link);
        Browser browser = enter(link);

        jdbc.sql("update portal_access set expires_at = now() where kind = 'LINK'").update();
        assertThat(new Browser(port).get(link).location()).isEqualTo(ENDED);
        assertThat(browser.get("/portal").status()).as("whoever is in stays in").isEqualTo(200);

        jdbc.sql("update portal_access set expires_at = now() where kind = 'SESSION'").update();
        assertThat(browser.get("/portal/deliveries").location()).isEqualTo(ENDED);
        assertThat(browser.get(ENDED).text()).contains("Your access has ended");
        access.cleanUp();
        assertThat(jdbc.sql("select count(*) from portal_access").query(Integer.class).single()).isZero();
    }

    @Test
    void theTenantEndsTheAccessOfOneCustomer() {
        Browser second = enter(link("shop-2", "{}"));
        String link = link("shop-1", "{}");

        Api.expect(204, api.delete("/v1/consumers/shop-1/portal-links"));

        assertThat(customer.get("/portal").location()).isEqualTo(ENDED);
        assertThat(new Browser(port).get(link).location()).isEqualTo(ENDED);
        assertThat(second.get("/portal").status()).isEqualTo(200);
        // a new consumer with the same key is somebody else
        Api.expect(204, api.delete("/v1/consumers/shop-2"));
        api.createConsumer("shop-2");
        assertThat(second.get("/portal").location()).isEqualTo(ENDED);
    }

    @Test
    void nobodySlipsInWhileTheAccessIsBeingEnded() throws Exception {
        try (ExecutorService threads = Executors.newFixedThreadPool(5)) {
            for (int round = 0; round < 40; round++) {
                String url = access.createLink(member.tenantId(), "shop-1", null, Duration.ofMinutes(10)).url();
                String token = url.substring(url.lastIndexOf('/') + 1);
                List<Future<Optional<String>>> entering = new ArrayList<>();
                for (int i = 0; i < 4; i++) {
                    entering.add(threads.submit(() -> access.enter(token)));
                }
                threads.submit(() -> access.endAll(member.tenantId(), "shop-1")).get();
                for (Future<Optional<String>> session : entering) {
                    session.get();
                }
                assertThat(jdbc.sql("select count(*) from portal_access a join consumer c on c.id = a.consumer_id where c.tenant_id = :id")
                        .param("id", member.tenantId()).query(Integer.class).single()).as("round " + round).isZero();
            }
        }
    }

    @Test
    void theLinkBackIsOnlyAWebAddress() {
        Browser browser = enter(link("shop-1", "{\"returnUrl\":\"https://acme.example/settings?a=1&b=\\u0027x\"}"));

        assertThat(browser.get("/portal").text()).contains("href=\"https://acme.example/settings?a=1&amp;b=&#39;x\"");
        assertThat(customer.get("/portal").text()).doesNotContain("Go back");
        for (String url : List.of("javascript:alert(1)", "//evil.example", "/settings", "data:text/html,x", "https:///x", "ftp://a.example", "")) {
            assertThat(api.post("/v1/consumers/shop-1/portal-links", "{\"returnUrl\":\"" + url + "\"}").status()).as(url).isEqualTo(400);
        }
    }

    @Test
    void theApiExplainsWrongRequests() {
        for (String body : List.of("{\"validMinutes\":0}", "{\"validMinutes\":10081}", "{\"validMinutes\":\"soon\"}")) {
            assertThat(api.post("/v1/consumers/shop-1/portal-links", body).status()).as(body).isEqualTo(400);
        }
        assertThat(api.post("/v1/consumers/nobody/portal-links", "{}").status()).isEqualTo(404);
        assertThat(api.delete("/v1/consumers/nobody/portal-links").status()).isEqualTo(404);
        assertThat(api.send("POST", "/v1/consumers/shop-1/portal-links", null, Map.of()).status()).as("no body").isEqualTo(201);
        Api stranger = Api.newTenant(port);
        assertThat(stranger.post("/v1/consumers/shop-1/portal-links", "{}").status()).isEqualTo(404);
        assertThat(stranger.delete("/v1/consumers/shop-1/portal-links").status()).isEqualTo(404);
        assertThat(customer.get("/portal").status()).isEqualTo(200);
    }

    @Test
    void aFormOfAnotherWebsiteDoesNothing() {
        UUID endpoint = api.createEndpoint("shop-1", URL).id();

        assertThat(customer.forge("/portal/endpoints/" + endpoint + "/delete").status()).isEqualTo(403);
        assertThat(customer.get("/portal/endpoints/" + endpoint).status()).isEqualTo(200);
        assertThat(new Browser(port).forge("/portal/endpoints/" + endpoint + "/delete").location()).isEqualTo(ENDED);
    }

    @Test
    void oneCustomerCannotUseUpTheEndpointsOfTheTenant() {
        String form = "/portal/endpoints/new";
        jdbc.sql("""
                        insert into endpoint (id, tenant_id, consumer_id, url, description, event_types, status)
                        select uuidv7(), tenant_id, id, :url, '', '{}', 'ACTIVE' from consumer, generate_series(1, :count)
                        where key = 'shop-1' and tenant_id = :tenant""")
                .param("url", URL).param("count", properties.endpoints()).param("tenant", member.tenantId()).update();

        Page refused = customer.submit(form, form, "url", URL, "description", "", "eventTypes", "");
        assertThat(refused.status()).isEqualTo(422);
        assertThat(refused.text()).contains("The limit of 20 endpoints is reached. Delete one that is not needed any more.");
        api.createEndpoint("shop-1", URL);

        // the limit of the whole tenant is none of the customer's business
        Api.expect(200, new Api(port, Api.ADMIN_TOKEN).put("/admin/tenants/" + member.tenantId() + "/limits", "{\"endpoints\":3}"));
        Browser second = enter(link("shop-2", "{}"));
        assertThat(second.submit(form, form, "url", URL, "description", "", "eventTypes", "").text())
                .contains("Please ask Acme about it.").doesNotContain("limit of 3");
    }

    @Test
    void oneCustomerCannotUseUpTheMessagesOfTheTenant() {
        String endpoint = "/portal/endpoints/" + api.createEndpoint("shop-1", URL).id();
        String delivery = "/portal/deliveries/" + deliveryId(api.send("shop-1", "a.b", "1"));
        for (int i = 0; i < Throttle.PORTAL_SENDINGS_PER_CONSUMER; i++) {
            assertThat(customer.submit(delivery, delivery + "/retry").location()).isEqualTo(delivery);
        }
        assertThat(customer.get(delivery).text()).doesNotContain("That was a lot");

        assertThat(customer.submit(delivery, delivery + "/retry").location()).isEqualTo(delivery);
        assertThat(customer.get(delivery).text()).contains("That was a lot in a short time");
        assertThat(customer.submit(endpoint, endpoint + "/test").location()).isEqualTo(endpoint);
        assertThat(customer.submit(endpoint, endpoint + "/replay", "hours", "24").location()).isEqualTo(endpoint);
        assertThat(customer.get(endpoint).text()).contains("That was a lot in a short time");
        assertThat(customer.submit(endpoint, endpoint + "/pause").location()).isEqualTo(endpoint);
        assertThat(team.submit("/app/consumers/shop-1", "/app/consumers/shop-1/endpoints/" + endpoint.substring(18) + "/activate").status()).isEqualTo(302);
        assertThat(team.submit("/app/consumers/shop-1", "/app/consumers/shop-1/endpoints/" + endpoint.substring(18) + "/test").location())
                .startsWith("/app/deliveries/");
    }

    @Test
    void theTeamCreatesAndEndsLinksByHand() {
        consumers.put(member.tenantId(), "shop-1", "<b>First</b>");
        Page page = team.submit("/app/consumers/shop-1", "/app/consumers/shop-1/portal-link", "hours", "24");
        Browser browser = enter(page.find("<code>http://localhost:8086(/portal/open/[\\w-]{43})</code>"));
        assertThat(browser.get("/portal").text()).contains("&lt;b&gt;First").doesNotContain("<b>First");
        assertThat(team.submit("/app/consumers/shop-1", "/app/consumers/shop-1/portal-link", "hours", "9999").status()).isEqualTo(400);

        assertThat(team.submit("/app/consumers/shop-1", "/app/consumers/shop-1/portal-end").location()).isEqualTo("/app/consumers/shop-1");
        assertThat(browser.get("/portal").location()).isEqualTo(ENDED);
    }

    @Test
    void anEmptyListIsASentenceAndNoEmptyTable() {
        assertThat(customer.get("/portal").text()).contains("You have no endpoints yet").doesNotContain("<table");
        assertThat(customer.get("/portal/deliveries").text()).contains("No deliveries match.").doesNotContain("<table");
        assertThat(team.get("/app/consumers/shop-1").text()).contains("No endpoints yet").doesNotContain("<table");
    }
}
