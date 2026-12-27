package io.github.todosievnikolay.signalferry.dashboard;

import static io.github.todosievnikolay.signalferry.support.Browser.PASSWORD;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.account.AccountService;
import io.github.todosievnikolay.signalferry.account.Member;
import io.github.todosievnikolay.signalferry.config.Ids;
import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.Browser;
import io.github.todosievnikolay.signalferry.support.Browser.Page;
import io.github.todosievnikolay.signalferry.support.DashboardTest;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.IntStream;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The pages of the dashboard, used like a person uses them. */
@DashboardTest
class DashboardIT {

    private static final String URL = "https://example.com/hook";

    @LocalServerPort
    private int port;
    @Autowired
    private AccountService accounts;
    @Autowired
    private DashboardQueries queries;
    @Autowired
    private JdbcClient jdbc;
    private Member member;
    private Browser browser;
    private Api api;

    @BeforeEach
    void createAccount() {
        jdbc.sql("delete from throttle").update();
        String email = UUID.randomUUID() + "@example.com";
        member = accounts.signUp("Acme", email, PASSWORD);
        browser = new Browser(port).signIn(email, PASSWORD);
        api = new Api(port, createKey("test"));
    }

    private String createKey(String name) {
        return browser.submit("/app/keys", "/app/keys", "name", name, "access", "every").find("<code>(sf_[^<]+)</code>");
    }

    private String endpointPath(Api.CreatedEndpoint endpoint) {
        return "/app/consumers/shop/endpoints/" + endpoint.id();
    }

    private Api.CreatedEndpoint shopWithEndpoint(String... eventTypes) {
        api.createConsumer("shop");
        return api.createEndpoint("shop", URL, eventTypes);
    }

    private String deliveryPath(UUID message) {
        return "/app/deliveries/" + api.deliveryOf(message).get("id").asString();
    }

    private void fail(UUID message, Instant createdAt) {
        jdbc.sql("""
                        update delivery set id = :id, status = 'FAILED', created_at = :at, completed_at = now(),
                                            attempt_count = 4, last_status_code = 500 where message_id = :message""")
                .param("id", Ids.lowestAt(createdAt)).param("at", createdAt.atOffset(ZoneOffset.UTC))
                .param("message", message).update();
    }

    @Test
    void everyPageOpensAndKeepsToItsOwnScripts() {
        Api.CreatedEndpoint endpoint = shopWithEndpoint("order.*");
        UUID message = api.send("shop", "order.created", "{\"total\":49.90}");
        List<String> pages = List.of("/app", "/app?range=WEEK", "/app/consumers", "/app/consumers?search=sho",
                "/app/new-consumer", "/app/consumers/shop", "/app/consumers/shop/endpoints/new", endpointPath(endpoint),
                endpointPath(endpoint) + "/edit", "/app/deliveries", "/app/deliveries?status=PENDING&consumer=shop&endpoint="
                + endpoint.id(), deliveryPath(message), "/app/keys", "/app/team", "/app/account", "/app/account/second-factor", "/app/problems");

        assertThat(pages).allSatisfy(path -> {
            Page page = browser.get(path);
            assertThat(page.status()).isEqualTo(200);
            assertThat(page.raw().headers().firstValue("Content-Type")).hasValue("text/html;charset=UTF-8");
            // the content security policy would block them
            assertThat(page.text()).contains("</html>").doesNotContainPattern("<script(?![^>]* src=)|<style|\\s(style|on\\w+)=\"")
                    .doesNotContain("th:", "??");
        });
        String css = browser.get("/app").find("href=\"(/assets/app-[0-9a-f]+\\.css)\"");
        assertThat(browser.get(css).raw().headers().firstValue("Cache-Control")).hasValueSatisfying(
                value -> assertThat(value).contains("max-age=31536000"));
    }

    /** Strangers get a start page only if the operator wants one, see DemoIT. */
    @Test
    void withoutTheDemoEverythingStartsWithTheDashboard() {
        Browser stranger = new Browser(port);

        assertThat(stranger.get("/").location()).isEqualTo("/app");
        assertThat(stranger.submit("/login", "/demo/send").status()).isEqualTo(404);
        assertThat(stranger.submit("/login", "/demo/switch", "down", "true").status()).isEqualTo(404);
        assertThat(new Api(port, null).post("/demo/receiver/" + UUID.randomUUID(), "{}").status()).isEqualTo(404);
    }

    @Test
    void anUnknownPageIsAPageToo() {
        for (String path : List.of("/app/nothing", "/app/deliveries/no-uuid", "/app/deliveries/" + UUID.randomUUID(),
                "/app/consumers/nobody", "/app/deliveries?status=LOST", "/join/wrong")) {
            Page page = browser.get(path);
            assertThat(page.status()).as(path).isEqualTo(404);
            assertThat(page.text()).contains("Nothing here");
        }
    }

    @Test
    void nobodySeesOrChangesTheDataOfAnotherCompany() {
        Api.CreatedEndpoint endpoint = shopWithEndpoint();
        UUID message = api.send("shop", "private.event", "{\"secret\":\"plan\"}");
        fail(message, Instant.now());
        String delivery = deliveryPath(message);
        String keyId = browser.get("/app/keys").find("/app/keys/([0-9a-f-]{36})/revoke");
        browser.submit("/app/team", "/app/team/invitations", "role", "EDITOR", "email", "colleague-" + member.email());
        String invitation = browser.get("/app/team").find("/app/team/invitations/([0-9a-f-]{36})/withdraw");
        String email = "stranger-" + member.email();
        accounts.signUp("Stranger", email, PASSWORD);
        Browser stranger = new Browser(port).signIn(email, PASSWORD);
        // the same key, so that a query that forgets the tenant would find the wrong consumer
        stranger.submit("/app/new-consumer", "/app/new-consumer", "key", "shop", "name", "Mine");
        String path = endpointPath(endpoint);

        for (String page : List.of(path, path + "/edit", delivery, "/app/deliveries?consumer=shop&endpoint=" + endpoint.id())) {
            assertThat(stranger.get(page).status()).as(page).isEqualTo(404);
        }
        for (String page : List.of("/app", "/app/deliveries", "/app/deliveries?endpoint=" + endpoint.id(),
                "/app/consumers/shop", "/app/keys", "/app/team")) {
            assertThat(stranger.get(page).text()).as(page).doesNotContain(URL, "private.event", keyId, invitation, "Acme");
        }
        for (String action : List.of(path + "/test", path + "/pause", path + "/activate", path + "/replay",
                path + "/rotate-secret", path + "/edit", path + "/delete", delivery + "/retry", delivery + "/skip", "/app/keys/" + keyId + "/revoke",
                "/app/team/invitations/" + invitation + "/withdraw", "/app/team/" + member.id() + "/remove", "/app/team/" + member.id() + "/role")) {
            assertThat(stranger.submit("/app", action, "role", "VIEWER", "hours", "24", "url", URL, "description", "", "eventTypes", "").status())
                    .as(action).isEqualTo(404);
        }

        assertThat(browser.get(path).text()).contains("Active", "1 failed");
        assertThat(browser.get(delivery).text()).contains("Failed", "plan");
        assertThat(browser.get("/app/team").text()).contains(invitation, member.email());
        assertThat(api.get("/v1/consumers").status()).isEqualTo(200);
    }

    @Test
    void textOfOthersIsShownAsText() {
        String evil = "<script>alert(1)</script>";
        api.createConsumer("shop");
        browser.submit("/app/consumers/shop", "/app/consumers/shop/rename", "name", evil);
        browser.submit("/app/consumers/shop", "/app/consumers/shop/endpoints/new", "url", URL + "?a=\"><b>",
                "description", evil, "eventTypes", "");
        browser.submit("/app/consumers/shop", "/app/consumers/shop/endpoints/new", "url", URL, "description", evil, "eventTypes", "");
        UUID message = api.send("shop", "a.b", "{\"text\":\"</code>" + evil + "\"}");

        for (String path : List.of("/app/consumers", "/app/consumers/shop", "/app/consumers?search=%3Cscript%3Ealert(1)%3C/script%3E",
                deliveryPath(message))) {
            assertThat(browser.get(path).text()).as(path).contains("&lt;script&gt;alert(1)").doesNotContain(evil, "\"><b>");
        }
    }

    @Test
    void aConsumerCanBeCreatedRenamedFoundAndDeleted() {
        Page wrong = browser.submit("/app/new-consumer", "/app/new-consumer", "key", "no spaces", "name", "Kettle & Co");
        assertThat(wrong.status()).isEqualTo(422);
        assertThat(wrong.text()).contains("Use 1 to 100 letters", "value=\"no spaces\"", "value=\"Kettle &amp; Co\"");

        assertThat(browser.submit("/app/new-consumer", "/app/new-consumer", "key", " kettle ", "name", "Kettle & Co").location())
                .isEqualTo("/app/consumers/kettle");
        assertThat(browser.get("/app/consumers/kettle").text()).contains("Consumer created.", "Kettle &amp; Co");
        assertThat(browser.get("/app/consumers/kettle").text()).as("a message is shown once").doesNotContain("Consumer created.");
        assertThat(browser.submit("/app/new-consumer", "/app/new-consumer", "key", "kettle", "name", "x").text())
                .contains("There is already a consumer with this id.");

        browser.submit("/app/consumers/kettle", "/app/consumers/kettle/rename", "name", "100% Tea");
        assertThat(browser.get("/app/consumers?search=KETT").text()).contains("100% Tea");
        // these have a meaning in SQL patterns
        assertThat(browser.get("/app/consumers?search=0%25").text()).contains("100% Tea");
        assertThat(browser.get("/app/consumers?search=k_ttle").text()).contains("Nothing matches this search.");

        browser.submit("/app/consumers/kettle", "/app/consumers/kettle/delete");
        assertThat(browser.get("/app/consumers").text()).contains("Consumer kettle deleted.", "No consumers yet.");
    }

    @Test
    void anEndpointShowsItsSecretOnceAndNeverStoresItInTheSession() {
        api.createConsumer("shop");
        String form = "/app/consumers/shop/endpoints/new";

        Page wrong = browser.submit(form, form, "url", "ftp://example.com", "description", "", "eventTypes", "order.*");
        Page wrongType = browser.submit(form, form, "url", URL, "description", "", "eventTypes", "order.*, not ok!");
        assertThat(wrong.status()).isEqualTo(422);
        assertThat(wrong.text()).contains("The URL must use https", "value=\"ftp://example.com\"", "value=\"order.*\"");
        assertThat(wrongType.text()).contains("&quot;ok!&quot; is not an event type");

        Page created = browser.submit(form, form, "url", URL, "description", "Till", "eventTypes", "order.*, invoice.paid");
        String secret = created.find("whsec_[A-Za-z0-9+/=]+");
        String path = created.find("/app/consumers/shop/endpoints/[0-9a-f-]{36}");

        assertThat(created.raw().headers().firstValue("Cache-Control")).hasValueSatisfying(
                value -> assertThat(value).contains("no-store"));
        assertThat(browser.get(path).text()).contains(URL, "Till", "order.*, invoice.paid").doesNotContain("whsec_");
        Page rotated = browser.submit(path, path + "/rotate-secret", "hours", "24");
        assertThat(rotated.find("whsec_[A-Za-z0-9+/=]+")).isNotEqualTo(secret);
        assertThat(inSessions("whsec_")).isZero();
        assertThat(browser.submit(path, path + "/rotate-secret", "hours", "1000000").status()).isEqualTo(400);
    }

    @Test
    void anApiKeyWorksUntilItIsRevoked() {
        String key = createKey("nightly job");
        assertThat(new Api(port, key).get("/v1/consumers").status()).isEqualTo(200);
        assertThat(browser.get("/app/keys").text()).contains("nightly job").doesNotContain(key);
        assertThat(inSessions(key)).isZero();

        String revoke = browser.get("/app/keys").find("nightly job[\\s\\S]*?(/app/keys/[0-9a-f-]{36}/revoke)");
        browser.submit("/app/keys", revoke);

        assertThat(new Api(port, key).get("/v1/consumers").status()).isEqualTo(401);
        assertThat(browser.get("/app/keys").text()).contains("Key revoked.", "Revoked <time");
    }

    @Test
    void aNewKeyMaySendAndNothingElseUnlessSomebodyChoosesMore() {
        String form = browser.get("/app/keys").text();
        assertThat(form).containsPattern("value=\"some\" checked").containsPattern("value=\"SEND\" checked")
                .doesNotContainPattern("value=\"(READ|PORTAL|MANAGE|every)\" checked");

        Page none = browser.submit("/app/keys", "/app/keys", "name", "till", "access", "some");
        assertThat(none.status()).isEqualTo(422);
        assertThat(none.text()).contains("Choose at least one.", "value=\"till\"", "What may it do?")
                .doesNotContain("Copy it now", "<td>till</td>");

        Page created = browser.submit("/app/keys", "/app/keys", "name", "till", "access", "some", "rights", "READ", "rights", "SEND");
        Api till = new Api(port, created.find("<code>(sf_[^<]+)</code>"));
        assertThat(created.text()).contains("Send events, read", "Everything", "Not seen yet");
        assertThat(till.get("/v1/consumers").status()).isEqualTo(200);
        assertThat(till.get("/v1/api-keys").status()).isEqualTo(403);
        assertThat(browser.get("/app/keys").text()).as("only the first key was never used")
                .containsPattern("(?s)<td>till</td>.*Not seen yet").containsOnlyOnce("Not seen yet");
        assertThat(browser.submit("/app/keys", "/app/keys", "name", "odd", "rights", "KEYS").status()).isEqualTo(404);
        assertThat(browser.get("/app/keys").text()).doesNotContain("<td>odd</td>");
    }

    private int inSessions(String text) {
        return jdbc.sql("""
                        select count(*) from dashboard_session_attributes
                        where position(convert_to(:text, 'UTF8') in attribute_bytes) > 0""")
                .param("text", text).query(Integer.class).single();
    }

    @Test
    void theLimitsAreShownAndExplainedWhenTheyAreReached() {
        Api.CreatedEndpoint endpoint = shopWithEndpoint();
        new Api(port, Api.ADMIN_TOKEN).put("/admin/tenants/" + member.tenantId() + "/limits",
                "{\"messagesPerSecond\":1,\"endpoints\":1,\"retentionDays\":1}");

        assertThat(browser.get("/app/usage").text())
                .contains("1 per second, up to 10 at once", "20 KB for one message", "1 of 1 used", "deleted after 1 day<", "<strong>0</strong>")
                .doesNotContain("Plans", "Earlier months", "<svg class=\"meter\"", "refused");
        assertThat(browser.get("/app/deliveries").text()).contains("kept for 1 day.");

        Page refused = browser.submit("/app/consumers/shop/endpoints/new", "/app/consumers/shop/endpoints/new",
                "url", URL, "description", "", "eventTypes", "");
        assertThat(refused.status()).isEqualTo(422);
        assertThat(refused.text()).contains("The limit of 1 endpoint is reached.", "value=\"" + URL + "\"");

        for (int i = 0; i < 12; i++) {
            api.post("/v1/consumers/shop/messages", "{\"eventType\":\"a.b\",\"payload\":{}}");
        }
        Page answer = browser.submit(endpointPath(endpoint), endpointPath(endpoint) + "/test");
        assertThat(answer.location()).isEqualTo(endpointPath(endpoint));
        assertThat(browser.get(answer.location()).text()).contains("The limit is 1 message per second");
    }

    @Test
    void anEndpointCanBeEditedPausedAndDeleted() {
        Api.CreatedEndpoint endpoint = shopWithEndpoint();
        String path = endpointPath(endpoint);
        jdbc.sql("update endpoint set consecutive_failures = 3 where id = :id").param("id", endpoint.id()).update();

        browser.submit(path + "/edit", path + "/edit", "url", URL, "description", "Main till", "eventTypes", "order.*");
        assertThat(browser.get(path).text()).contains("Changes saved.", "Main till", "order.*", "Failing", "3 failures in a row.");

        browser.submit(path, path + "/pause");
        assertThat(browser.get(path).text()).contains("Paused").doesNotContain("Send test event");
        assertThat(browser.submit(path, path + "/test").location()).isEqualTo(path);
        assertThat(browser.get(path).text()).contains("This endpoint is switched off; activate it first.");
        browser.submit(path, path + "/activate");
        assertThat(browser.get(path).text()).contains("The endpoint is active again.", "Send test event");

        assertThat(browser.submit(path, path + "/delete").location()).isEqualTo("/app/consumers/shop");
        assertThat(browser.get(path).status()).isEqualTo(404);
    }

    @Test
    void aTestEventGoesToThisEndpointOnlyWhateverItListensTo() {
        Api.CreatedEndpoint endpoint = shopWithEndpoint("invoice.paid");
        api.createEndpoint("shop", "https://example.com/other");
        String path = endpointPath(endpoint);

        Page answer = browser.submit(path, path + "/test");

        assertThat(answer.location()).startsWith("/app/deliveries/");
        assertThat(browser.get(answer.location()).text()).contains("signalferry.test", "data-live=\"true\"", "The first attempt is after");
        assertThat(api.get("/v1/deliveries").json().get("data")).singleElement().satisfies(
                delivery -> assertThat(delivery.get("endpointId").asString()).isEqualTo(endpoint.id().toString()));
    }

    @Test
    void failedDeliveriesCanBeSentAgainOneByOneAndTogether() {
        Api.CreatedEndpoint endpoint = shopWithEndpoint();
        UUID first = api.send("shop", "a.first", "{}");
        UUID second = api.send("shop", "a.second", "{}");
        fail(first, Instant.now().minus(Duration.ofHours(30)));
        fail(second, Instant.now().minus(Duration.ofHours(29)));
        String path = endpointPath(endpoint);

        assertThat(browser.get(deliveryPath(first)).text()).contains("All attempts are used up,").doesNotContain("data-live");
        browser.submit(deliveryPath(first), deliveryPath(first) + "/retry");
        assertThat(api.deliveryOf(first).get("status").asString()).isEqualTo("PENDING");

        browser.submit(path, path + "/replay", "hours", "24");
        assertThat(browser.get(path).text()).contains("Nothing has failed in this period.");
        browser.submit(path, path + "/replay", "hours", "72");
        assertThat(browser.get(path).text()).contains("1 delivery is sent again.");
        assertThat(api.deliveryOf(second).get("status").asString()).isEqualTo("PENDING");
    }

    @Test
    void anEventInLineShowsWhatItWaitsForAndTheFirstOneCanBeSkipped() {
        shopWithEndpoint();
        List<UUID> line = Stream.of("order.created", "order.paid", "order.shipped").map(event -> UUID.fromString(Api.expect(202,
                api.post("/v1/consumers/shop/messages", "{\"eventType\":\"" + event + "\",\"payload\":{},\"orderingKey\":\"<order 17>\"}"))
                .json().get("id").asString())).toList();
        String first = deliveryPath(line.get(0));
        String second = deliveryPath(line.get(1));

        assertThat(browser.get("/app/deliveries").text()).contains("In line", "Waiting");
        assertThat(browser.get(first).text()).contains("The first attempt is after", "Send now", "Skip this event", "&lt;order 17&gt;")
                .doesNotContain("<order 17>");
        Page waiting = browser.get(second);
        assertThat(waiting.text()).contains("It is sent after <a href=\"" + first + "\">order.created</a>", "Skip this event", "data-live")
                .doesNotContain("Send now");
        // from a page that was opened before
        browser.submit(second, second + "/retry");
        assertThat(browser.get(second).text()).contains("An earlier event with the same ordering key comes first.");

        assertThat(browser.submit(first, first + "/skip").location()).isEqualTo(first);
        assertThat(browser.get(first).text()).contains("Somebody has skipped it,", "Send again").doesNotContain("Skip this event", "data-live");
        assertThat(browser.get(second).text()).contains("Send now").doesNotContain("It is sent after");
        assertThat(browser.get(deliveryPath(line.get(2))).text()).contains("It is sent after <a href=\"" + second + "\">order.paid</a>");
        // twice from two windows
        browser.submit(second, first + "/skip");
        assertThat(browser.get(first).text()).contains("This delivery is already finished.");
        // without a key nobody waits, so there is nothing to skip
        assertThat(browser.get(deliveryPath(api.send("shop", "a.b", "{}"))).text()).doesNotContain("Skip this event", "Ordering key");
    }

    @Test
    void deliveriesCanBeFilteredAndHavePages() {
        Api.CreatedEndpoint endpoint = shopWithEndpoint();
        List<UUID> messages = IntStream.rangeClosed(1, 51).mapToObj(i -> api.send("shop", "event.n" + i, "{}")).toList();
        fail(messages.get(50), Instant.now());

        Page newest = browser.get("/app/deliveries?consumer=shop&endpoint=" + endpoint.id());
        assertThat(newest.text()).contains("event.n51<", "event.n2<", "Only for").doesNotContain("event.n1<", ">Newest<");
        String older = newest.find("rel=\"next\"\\s+href=\"([^\"]+)\"").replace("&amp;", "&");
        assertThat(older).contains("consumer=shop", "endpoint=" + endpoint.id());
        assertThat(browser.get(older).text()).contains("event.n1<", ">Newest<").doesNotContain("event.n2<", "rel=\"next\"");

        assertThat(browser.get("/app/deliveries?status=FAILED").text()).contains("event.n51<").doesNotContain("event.n50<");
        assertThat(browser.get("/app/deliveries?consumer=nobody").text()).contains("No deliveries match.");
        // an empty field of the form is no filter
        assertThat(browser.get("/app/deliveries?status=&consumer=").text()).contains("event.n51<");
    }

    @Test
    void theOverviewCountsWhatWasCreatedInThePeriod() {
        shopWithEndpoint();
        Instant now = Instant.now();
        fail(api.send("shop", "a.b", "{}"), now.minus(Duration.ofMinutes(1)));
        fail(api.send("shop", "a.b", "{}"), now.minus(Duration.ofHours(20)));
        fail(api.send("shop", "a.b", "{}"), now.minus(Duration.ofDays(3)));
        fail(api.send("shop", "a.b", "{}"), now.minus(Duration.ofDays(9)));
        api.send("shop", "a.b", "{}");

        DashboardQueries.Period day = queries.period(member.tenantId(), DashboardQueries.Range.DAY);
        DashboardQueries.Period week = queries.period(member.tenantId(), DashboardQueries.Range.WEEK);

        assertThat(day.slots()).hasSize(24);
        assertThat(List.of(day.failed(), day.open(), day.delivered(), day.total())).containsExactly(2L, 1L, 0L, 3L);
        assertThat(day.slots().getLast().end()).isAfter(now);
        assertThat(day.slots().stream().filter(slot -> slot.failed() > 0).toList()).allSatisfy(
                slot -> assertThat(slot.end()).isEqualTo(slot.start().plus(Duration.ofHours(1))));
        assertThat(week.slots()).hasSize(28);
        assertThat(week.failed()).isEqualTo(3);
        assertThat(browser.get("/app?range=WEEK").text()).contains("Last 7 days", "data-failed=\"1\"")
                .containsPattern(Pattern.compile("<strong>4</strong>"));
    }

    @Test
    void theOverviewListsEndpointsWithProblems() {
        Api.CreatedEndpoint resting = shopWithEndpoint();
        Api.CreatedEndpoint disabled = api.createEndpoint("shop", "https://example.com/gone");
        api.createEndpoint("shop", "https://example.com/fine");
        api.send("shop", "a.b", "{}");
        jdbc.sql("""
                        update endpoint set consecutive_failures = 7, failing_since = now(),
                                            circuit_open_until = now() + interval '1 hour' where id = :id""")
                .param("id", resting.id()).update();
        jdbc.sql("update endpoint set status = 'DISABLED', status_reason = 'the receiver answered 410 Gone' where id = :id")
                .param("id", disabled.id()).update();

        assertThat(browser.get("/app").text()).contains("Resting", "7 failures in a row.", "Switched off because the receiver "
                + "answered 410 Gone.", URL).doesNotContain("https://example.com/fine");
        assertThat(browser.get(endpointPath(resting)).text()).contains("Try again now");
        assertThat(browser.get(endpointPath(disabled)).text()).contains("Activate").doesNotContain("Send test event");
    }

    @Test
    void anotherPageListsAllEndpointsWithProblems() {
        api.createConsumer("shop");
        List<String> urls = IntStream.range(0, 7).mapToObj(i -> URL + "/" + i).toList();
        urls.forEach(url -> api.createEndpoint("shop", url));
        api.createEndpoint("shop", URL + "/fine", "other");
        api.send("shop", "order.created", "{}");
        assertThat(browser.get("/app/problems").text()).contains("None. Every active endpoint").doesNotContain(URL, "switched off, or");
        String fail = "update endpoint set consecutive_failures = 9, failing_since = now() where tenant_id = :id and url like :url";
        jdbc.sql(fail).param("id", member.tenantId()).param("url", URL + "/_").update();

        String overview = browser.get("/app").text();
        assertThat(urls.stream().filter(overview::contains)).hasSize(6);
        assertThat(overview).contains("href=\"/app/problems\"");
        assertThat(browser.get("/app/problems").text()).contains(urls).contains("9 failures in a row").doesNotContain("/fine", "These are the first");

        jdbc.sql("update endpoint set consecutive_failures = 0, failing_since = null where url = :url").param("url", urls.getFirst()).update();
        assertThat(browser.get("/app").text()).contains(urls.subList(1, 7)).doesNotContain("href=\"/app/problems\"");
    }

    @Test
    void theFirstStepsFollowTheProgress() {
        assertThat(browser.get("/app").text()).contains("Send your first webhook", ">Add a consumer</a>", "http://localhost:8086/v1/");
        shopWithEndpoint();
        assertThat(browser.get("/app").text()).contains("Send your first webhook").doesNotContain(">Add a consumer</a>");
        api.send("shop", "a.b", "{}");
        assertThat(browser.get("/app").text()).contains("Last 24 hours").doesNotContain("Send your first webhook");
    }
}
