package io.github.todosievnikolay.signalferry.activity;

import static io.github.todosievnikolay.signalferry.support.Api.expect;
import static io.github.todosievnikolay.signalferry.support.Browser.PASSWORD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import io.github.todosievnikolay.signalferry.account.AccountService;
import io.github.todosievnikolay.signalferry.account.Member;
import io.github.todosievnikolay.signalferry.config.Ids;
import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.Browser;
import io.github.todosievnikolay.signalferry.support.Browser.Page;
import io.github.todosievnikolay.signalferry.support.DashboardTest;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.stream.Collectors;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.IllegalTransactionStateException;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;
import tools.jackson.databind.JsonNode;

/** Who has changed what. */
@DashboardTest
class ActivityIT {

    private static final String URL = "https://example.com/hook";

    @LocalServerPort
    private int port;
    @Autowired
    private AccountService accounts;
    @Autowired
    private ActivityLog log;
    @Autowired
    private JdbcClient jdbc;
    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping mappings;
    private Member owner;
    private Browser browser;

    @BeforeEach
    void createAccount() {
        jdbc.sql("delete from throttle").update();
        String email = "owner-" + UUID.randomUUID() + "@example.com";
        owner = accounts.signUp("Acme", email, PASSWORD);
        browser = new Browser(port).signIn(email, PASSWORD);
    }

    private Api apiWithKey(String name) {
        return new Api(port, browser.submit("/app/keys", "/app/keys", "name", name, "access", "every").find("<code>(sf_[^<]+)</code>"));
    }

    private List<Entry> entries() {
        return log.list(owner.tenantId(), new ActivityLog.Filter(null, null, null), null, 100).data();
    }

    /** What the block has added to the log, oldest first, as {@code action subject | detail}. */
    private List<String> logged(Runnable block) {
        int before = entries().size();
        block.run();
        List<Entry> all = entries();
        return all.subList(0, all.size() - before).reversed().stream()
                .map(entry -> entry.action() + " " + entry.subject().name() + " | " + entry.detail()).toList();
    }

    private static final String EVERY_CALL_OF_AN_APPLICATION = "applications do this all day long";
    private static final String ONLY_LOOKS = "changes nothing that lasts";
    private static final String NOT_SIGNED_IN_YET = "signing in is not in the log";

    /** Everything that can change something. A new action has to be added here, with its entry or with the reason for none. */
    private static final Map<String, Object> CHANGES = Map.ofEntries(
            Map.entry("PUT /v1/consumers/{consumer}", Set.of(Action.CONSUMER_CREATED, Action.CONSUMER_RENAMED)),
            Map.entry("DELETE /v1/consumers/{consumer}", Set.of(Action.CONSUMER_DELETED)),
            Map.entry("POST /v1/consumers/{consumer}/endpoints", Set.of(Action.ENDPOINT_CREATED)),
            Map.entry("PATCH /v1/consumers/{consumer}/endpoints/{id}",
                    Set.of(Action.ENDPOINT_CHANGED, Action.ENDPOINT_PAUSED, Action.ENDPOINT_ACTIVATED)),
            Map.entry("DELETE /v1/consumers/{consumer}/endpoints/{id}", Set.of(Action.ENDPOINT_DELETED)),
            Map.entry("POST /v1/consumers/{consumer}/endpoints/{id}/rotate-secret", Set.of(Action.SECRET_REPLACED)),
            Map.entry("POST /v1/consumers/{consumer}/endpoints/{id}/replay-failed", Set.of(Action.DELIVERIES_REPLAYED)),
            Map.entry("POST /v1/consumers/{consumer}/endpoints/{id}/test", ONLY_LOOKS),
            Map.entry("POST /v1/consumers/{consumer}/sources", Set.of(Action.SOURCE_CREATED)),
            Map.entry("PUT /v1/consumers/{consumer}/sources/{id}/secret", Set.of(Action.SOURCE_SECRET_SET)),
            Map.entry("DELETE /v1/consumers/{consumer}/sources/{id}", Set.of(Action.SOURCE_DELETED)),
            Map.entry("POST /in/{id}", EVERY_CALL_OF_AN_APPLICATION),
            Map.entry("POST /in/{id}/{secret}", EVERY_CALL_OF_AN_APPLICATION),
            Map.entry("POST /v1/consumers/{consumer}/messages", EVERY_CALL_OF_AN_APPLICATION),
            Map.entry("POST /v1/consumers/{consumer}/portal-links", EVERY_CALL_OF_AN_APPLICATION),
            Map.entry("DELETE /v1/consumers/{consumer}/portal-links", Set.of(Action.PORTAL_ACCESS_ENDED)),
            Map.entry("POST /v1/deliveries/{id}/retry", ONLY_LOOKS),
            Map.entry("POST /v1/deliveries/{id}/skip", Set.of(Action.DELIVERY_SKIPPED)),
            Map.entry("PUT /v1/event-types/{name}", Set.of(Action.EVENT_TYPE_ADDED, Action.EVENT_TYPE_CHANGED)),
            Map.entry("DELETE /v1/event-types/{name}", Set.of(Action.EVENT_TYPE_REMOVED)),
            Map.entry("POST /v1/api-keys", Set.of(Action.KEY_CREATED)),
            Map.entry("DELETE /v1/api-keys/{id}", Set.of(Action.KEY_REVOKED)),

            Map.entry("POST /admin/tenants", Set.of(Action.KEY_CREATED)),
            Map.entry("PUT /admin/tenants/{id}/limits", Set.of(Action.LIMITS_CHANGED)),
            Map.entry("PUT /admin/tenants/{id}/plan", Set.of(Action.PLAN_CHANGED)),
            Map.entry("POST /admin/tenants/{id}/invitations", Set.of(Action.MEMBER_INVITED)),
            Map.entry("POST /admin/password-resets", Set.of(Action.PASSWORD_LINK_CREATED)),
            Map.entry("POST /admin/second-factor-resets", Set.of(Action.SECOND_FACTOR_OFF)),

            Map.entry("POST /app/new-consumer", Set.of(Action.CONSUMER_CREATED)),
            Map.entry("POST /app/consumers/{consumer}/rename", Set.of(Action.CONSUMER_RENAMED)),
            Map.entry("POST /app/consumers/{consumer}/delete", Set.of(Action.CONSUMER_DELETED)),
            Map.entry("POST /app/consumers/{consumer}/portal-link", Set.of(Action.PORTAL_LINK_CREATED)),
            Map.entry("POST /app/consumers/{consumer}/portal-end", Set.of(Action.PORTAL_ACCESS_ENDED)),
            Map.entry("POST /app/consumers/{consumer}/sources/new", Set.of(Action.SOURCE_CREATED)),
            Map.entry("POST /app/consumers/{consumer}/sources/{id}/secret", Set.of(Action.SOURCE_SECRET_SET)),
            Map.entry("POST /app/consumers/{consumer}/sources/{id}/delete", Set.of(Action.SOURCE_DELETED)),
            Map.entry("POST {scope}/endpoints/new", Set.of(Action.ENDPOINT_CREATED)),
            Map.entry("POST {scope}/endpoints/{id}/edit", Set.of(Action.ENDPOINT_CHANGED)),
            Map.entry("POST {scope}/endpoints/{id}/template", Set.of(Action.ENDPOINT_CHANGED)),
            Map.entry("POST {scope}/endpoints/{id}/template/preview", ONLY_LOOKS),
            Map.entry("POST {scope}/endpoints/{id}/conditions", Set.of(Action.ENDPOINT_CHANGED)),
            Map.entry("POST {scope}/endpoints/{id}/conditions/preview", ONLY_LOOKS),
            Map.entry("POST {scope}/endpoints/{id}/headers", Set.of(Action.ENDPOINT_CHANGED)),
            Map.entry("POST {scope}/endpoints/{id}/headers/remove", Set.of(Action.ENDPOINT_CHANGED)),
            Map.entry("POST {scope}/endpoints/{id}/test", ONLY_LOOKS),
            Map.entry("POST {scope}/endpoints/{id}/activate", Set.of(Action.ENDPOINT_ACTIVATED)),
            Map.entry("POST {scope}/endpoints/{id}/pause", Set.of(Action.ENDPOINT_PAUSED)),
            Map.entry("POST {scope}/endpoints/{id}/replay", Set.of(Action.DELIVERIES_REPLAYED)),
            Map.entry("POST {scope}/endpoints/{id}/rotate-secret", Set.of(Action.SECRET_REPLACED)),
            Map.entry("POST {scope}/endpoints/{id}/delete", Set.of(Action.ENDPOINT_DELETED)),
            Map.entry("POST /app/deliveries/{id}/retry", ONLY_LOOKS),
            Map.entry("POST /app/deliveries/{id}/skip", Set.of(Action.DELIVERY_SKIPPED)),
            Map.entry("POST /portal/deliveries/{id}/retry", ONLY_LOOKS),
            Map.entry("POST /portal/deliveries/{id}/skip", Set.of(Action.DELIVERY_SKIPPED)),
            Map.entry("PUT /v1/notices", Set.of(Action.NOTICES_ON)),
            Map.entry("DELETE /v1/notices", Set.of(Action.NOTICES_OFF)),
            Map.entry("POST /app/notices/on", Set.of(Action.NOTICES_ON)),
            Map.entry("POST /app/notices/off", Set.of(Action.NOTICES_OFF)),
            Map.entry("POST /app/events/new", Set.of(Action.EVENT_TYPE_ADDED)),
            Map.entry("POST /app/events/{name}/edit", Set.of(Action.EVENT_TYPE_CHANGED)),
            Map.entry("POST /app/events/{name}/delete", Set.of(Action.EVENT_TYPE_REMOVED)),
            Map.entry("POST /app/keys", Set.of(Action.KEY_CREATED)),
            Map.entry("POST /app/keys/{id}/revoke", Set.of(Action.KEY_REVOKED)),
            Map.entry("POST /app/team/invitations", Set.of(Action.MEMBER_INVITED)),
            Map.entry("POST /app/team/invitations/{id}/withdraw", Set.of(Action.INVITATION_WITHDRAWN)),
            Map.entry("POST /app/team/{id}/role", Set.of(Action.ROLE_CHANGED)),
            Map.entry("POST /app/team/{id}/remove", Set.of(Action.MEMBER_REMOVED)),
            Map.entry("POST /app/team/second-factor/require", Set.of(Action.SECOND_FACTOR_REQUIRED)),
            Map.entry("POST /app/team/second-factor/stop-requiring", Set.of(Action.SECOND_FACTOR_OPTIONAL)),
            Map.entry("POST /app/account/password", Set.of(Action.PASSWORD_CHANGED)),
            Map.entry("POST /app/account/second-factor/start", "it is on only after the first code"),
            Map.entry("POST /app/account/second-factor/confirm", Set.of(Action.SECOND_FACTOR_ON)),
            Map.entry("POST /app/account/second-factor/recovery-codes", Set.of(Action.RECOVERY_CODES_REPLACED)),
            Map.entry("POST /app/account/second-factor/off", Set.of(Action.SECOND_FACTOR_OFF)),
            Map.entry("POST /app/account/warnings", "concerns only the mailbox of this member"),
            Map.entry("POST /app/account/confirmation", "sends an email to the member"),
            Map.entry("POST /signup", Set.of(Action.MEMBER_JOINED)),
            Map.entry("POST /join/{token}", Set.of(Action.MEMBER_JOINED)),
            Map.entry("POST /reset-password/{token}", Set.of(Action.PASSWORD_CHANGED)),
            Map.entry("POST /forgot-password", "anybody can ask for this email, and only the mailbox gets the link"),
            Map.entry("POST /confirm-email/{token}", "says only that the mailbox works"),
            Map.entry("POST /login/code", NOT_SIGNED_IN_YET),
            Map.entry("POST /portal/leave", NOT_SIGNED_IN_YET));

    private Set<String> changingRoutes() {
        return mappings.getHandlerMethods().entrySet().stream()
                // the public demo has no team that could read a log
                .filter(entry -> !entry.getValue().getBeanType().getPackageName().endsWith(".demo"))
                .flatMap(entry -> entry.getKey().getMethodsCondition().getMethods().stream()
                        .filter(method -> method != RequestMethod.GET)
                        .flatMap(method -> entry.getKey().getPatternValues().stream().map(path -> method + " "
                                + path.replaceFirst("^(/app/consumers/\\{consumer}|/portal)(?=/endpoints)", "{scope}"))))
                .collect(Collectors.toCollection(TreeSet::new));
    }

    @Test
    void everyChangeIsInTheLogOrHasAReasonNotToBe() {
        assertThat(changingRoutes()).isEqualTo(new TreeSet<>(CHANGES.keySet()));

        Set<Object> written = new HashSet<>(Set.of(Action.ENDPOINT_SWITCHED_OFF));
        CHANGES.values().stream().filter(Set.class::isInstance).forEach(actions -> written.addAll((Set<?>) actions));
        assertThat(written).containsExactlyInAnyOrderElementsOf(EnumSet.allOf(Action.class));
    }

    @Test
    void whatTheTeamDoesWithConsumersAndEndpoints() {
        List<String> consumer = logged(() -> {
            browser.submit("/app/new-consumer", "/app/new-consumer", "key", "shop", "name", "Kettle");
            browser.submit("/app/consumers/shop", "/app/consumers/shop/rename", "name", "Kettle & Co");
            browser.submit("/app/consumers/shop", "/app/consumers/shop/rename", "name", "Kettle & Co");
        });
        assertThat(consumer).containsExactly("CONSUMER_CREATED shop | name: Kettle", "CONSUMER_RENAMED shop | name: Kettle → Kettle & Co");

        String page = "/app/consumers/shop/endpoints/";
        assertThat(logged(() -> browser.submit(page + "new", page + "new", "url", URL, "description", "", "eventTypes", "")))
                .containsExactly("ENDPOINT_CREATED " + URL + " | ");
        UUID id = entries().getFirst().subject().id();
        String endpoint = page + id;
        assertThat(logged(() -> {
            browser.submit(endpoint + "/edit", endpoint + "/edit", "url", URL + "?v=2", "description", "Till", "eventTypes", "order.*");
            // the same once more
            browser.submit(endpoint + "/edit", endpoint + "/edit", "url", URL + "?v=2", "description", "Till", "eventTypes", "order.*");
            browser.submit(endpoint + "/template", endpoint + "/template", "template", "{\"text\":\"{{ type }}\"}");
            browser.submit(endpoint + "/template", endpoint + "/template", "template", "{\"text\":\"{{ id }}\"}");
            browser.submit(endpoint + "/template", endpoint + "/template", "template", "");
            browser.submit(endpoint + "/headers", endpoint + "/headers", "name", "X-Key", "value", "a");
            browser.submit(endpoint + "/headers", endpoint + "/headers", "name", "X-Key", "value", "b");
            browser.submit(endpoint + "/headers", endpoint + "/headers", "name", "X-Key", "value", "b");
            browser.submit(endpoint + "/headers", endpoint + "/headers/remove", "name", "X-Key");
            browser.submit(endpoint, endpoint + "/pause");
            browser.submit(endpoint, endpoint + "/pause");
            browser.submit(endpoint, endpoint + "/activate");
            browser.submit(endpoint, endpoint + "/rotate-secret", "hours", "24");
            browser.submit(endpoint, endpoint + "/test");
            browser.submit(endpoint, endpoint + "/replay", "hours", "24");
        })).containsExactly(
                "ENDPOINT_CHANGED " + URL + "?v=2 | URL: " + URL + " → " + URL + "?v=2; events: every → order.*; description: none → “Till”",
                "ENDPOINT_CHANGED " + URL + "?v=2 | template added", "ENDPOINT_CHANGED " + URL + "?v=2 | template changed",
                "ENDPOINT_CHANGED " + URL + "?v=2 | template removed", "ENDPOINT_CHANGED " + URL + "?v=2 | headers: none → X-Key",
                "ENDPOINT_CHANGED " + URL + "?v=2 | new value of X-Key", "ENDPOINT_CHANGED " + URL + "?v=2 | headers: X-Key → none",
                "ENDPOINT_PAUSED " + URL + "?v=2 | ",
                "ENDPOINT_ACTIVATED " + URL + "?v=2 | ", "SECRET_REPLACED " + URL + "?v=2 | the old one worked for another 24 hours");

        jdbc.sql("update delivery set status = 'FAILED', completed_at = now() where endpoint_id = :id").param("id", id).update();
        List<String> replayed = logged(() -> browser.submit(endpoint, endpoint + "/replay", "hours", "24"));
        assertThat(replayed).singleElement().asString().startsWith("DELIVERIES_REPLAYED " + URL + "?v=2 | 1 delivery since 20").endsWith(" UTC");
        String delivery = jdbc.sql("select id::text from delivery where endpoint_id = :id").param("id", id).query(String.class).single();
        assertThat(logged(() -> browser.submit("/app/deliveries/" + delivery, "/app/deliveries/" + delivery + "/skip")))
                .containsExactly("DELIVERY_SKIPPED " + URL + "?v=2 | signalferry.test, delivery " + delivery);

        assertThat(logged(() -> {
            browser.submit("/app/consumers/shop", "/app/consumers/shop/portal-end");
            browser.submit(endpoint, endpoint + "/delete");
            browser.submit("/app/consumers/shop", "/app/consumers/shop/delete");
        })).containsExactly("PORTAL_ACCESS_ENDED shop | ", "ENDPOINT_DELETED " + URL + "?v=2 | ", "CONSUMER_DELETED shop | name: Kettle & Co");
        assertThat(entries()).allSatisfy(entry -> {
            assertThat(entry.by()).isEqualTo(new Actor(Actor.Kind.MEMBER, owner.id(), owner.email()));
            assertThat(entry.at()).isBetween(Instant.now().minus(Duration.ofMinutes(5)), Instant.now().plusSeconds(5));
            assertThat(entry.consumer()).isEqualTo(entry.action() == Action.MEMBER_JOINED ? null : "shop");
        });
        // all of it can still be found, although nothing of it exists any more
        assertThat(browser.get("/app/activity?subject=" + id).text()).contains("Added an endpoint", "Deleted an endpoint", "Gave up a delivery")
                .doesNotContain("Deleted a consumer");
    }

    @Test
    void whatTheTeamDoesWithSources() {
        browser.submit("/app/new-consumer", "/app/new-consumer", "key", "shop", "name", "");
        String sources = "/app/consumers/shop/sources/";
        List<String> stripe = logged(() -> {
            String page = browser.submit(sources + "new", sources + "new", "sender", "STRIPE", "name", "").location();
            browser.submit(page, page + "/secret", "secret", "sk_test_not_this_one");
            browser.submit(page, page + "/secret", "secret", "whsec_stripe-has-shown-this");
            browser.submit(page, page + "/delete");
        });
        assertThat(stripe).containsExactly("SOURCE_CREATED stripe | sender: Stripe", "SOURCE_SECRET_SET stripe | ",
                "SOURCE_DELETED stripe | sender: Stripe");
        assertThat(entries().getFirst().consumer()).isEqualTo("shop");

        String secret = browser.submit(sources + "new", sources + "new", "sender", "OTHER", "name", "backup").find("/in/[\\w-]+/([\\w-]+)");
        assertThat(jdbc.sql("select string_agg(activity::text, ' ') from activity where tenant_id = :id").param("id", owner.tenantId())
                .query(String.class).single()).contains("SOURCE_SECRET_SET").doesNotContain(secret, "whsec_");
    }

    @Test
    void whatTheTeamDoesWithNotices() {
        List<String> notices = logged(() -> {
            browser.submit("/app/notices", "/app/notices/on");
            browser.submit("/app/notices", "/app/notices/on");
            browser.submit("/app/notices", "/app/notices/off");
            browser.submit("/app/notices", "/app/notices/off");
        });
        assertThat(notices).hasSize(2);
        assertThat(notices.getFirst()).matches("NOTICES_ON signalferry-notices-\\w+ \\| ");
        assertThat(notices.getLast()).isEqualTo(notices.getFirst().replace("_ON", "_OFF"));
    }

    @Test
    void whatTheTeamDoesWithEventsKeysAndPeople() {
        assertThat(logged(() -> {
            browser.submit("/app/events/new", "/app/events/new", "name", "order.paid", "description", "Paid", "example", "{\"total\":1}");
            browser.submit("/app/events/order.paid/edit", "/app/events/order.paid/edit", "description", "Paid", "example", "{\"total\":1}");
            browser.submit("/app/events/order.paid/edit", "/app/events/order.paid/edit", "description", "Paid", "example", "{\"total\":2}");
            browser.submit("/app/events/order.paid/edit", "/app/events/order.paid/delete");
        })).containsExactly("EVENT_TYPE_ADDED order.paid | ", "EVENT_TYPE_CHANGED order.paid | ", "EVENT_TYPE_REMOVED order.paid | ");

        assertThat(logged(() -> {
            browser.submit("/app/keys", "/app/keys", "name", "report", "access", "some", "rights", "READ", "rights", "ACTIVITY");
            String revoke = browser.get("/app/keys").find("/app/keys/[\\w-]+/revoke");
            browser.submit("/app/keys", revoke);
            // from a page that was opened before
            browser.submit("/app/keys", revoke);
        })).containsExactly("KEY_CREATED report | may only: Read, Read the activity log", "KEY_REVOKED report | ");

        String colleague = "colleague-" + UUID.randomUUID() + "@example.com";
        assertThat(logged(() -> {
            browser.submit("/app/team", "/app/team/invitations", "email", "wrong@example.com", "role", "OWNER");
            browser.submit("/app/team", browser.get("/app/team").find("/app/team/invitations/[\\w-]+/withdraw"));
            browser.submit("/app/team", "/app/team/invitations", "email", colleague, "role", "VIEWER");
        })).containsExactly("MEMBER_INVITED wrong@example.com | role: Owner", "INVITATION_WITHDRAWN wrong@example.com | ",
                "MEMBER_INVITED " + colleague + " | role: Viewer");
        String link = browser.submit("/app/team", "/app/team/invitations", "email", colleague, "role", "VIEWER")
                .find("http://localhost:8086(/join/[\\w-]+)");
        assertThat(logged(() -> new Browser(port).submit(link, link, "password", PASSWORD)))
                .containsExactly("MEMBER_JOINED " + colleague + " | role: Viewer");
        Entry joined = entries().getFirst();
        assertThat(joined.by()).isEqualTo(new Actor(Actor.Kind.MEMBER, joined.subject().id(), colleague));

        String page = "/app/team/" + joined.subject().id();
        assertThat(logged(() -> {
            browser.submit("/app/team", page + "/role", "role", "EDITOR");
            browser.submit("/app/team", page + "/role", "role", "EDITOR");
            browser.submit("/app/team", page + "/remove");
            browser.submit("/app/account", "/app/account/password", "current", "not my password", "next", "another long password");
            browser.submit("/app/account", "/app/account/password", "current", PASSWORD, "next", "another long password");
        })).containsExactly("ROLE_CHANGED " + colleague + " | role: Viewer → Editor", "MEMBER_REMOVED " + colleague + " | ",
                "PASSWORD_CHANGED " + owner.email() + " | ");
        assertThat(entries().get(1).by().name()).isEqualTo(owner.email());
    }

    @Test
    void anApplicationThatRepeatsItselfIsNoNews() {
        Api api = apiWithKey("shop backend");
        assertThat(logged(() -> {
            for (int i = 0; i < 3; i++) {
                expect(200, api.put("/v1/consumers/shop", "{\"name\":\"Kettle\"}"));
                expect(200, api.put("/v1/event-types/order.paid", "{\"description\":\"Paid\",\"example\":{\"a\":1,\"b\":2}}"));
                expect(201, api.post("/v1/consumers/shop/portal-links", "{}"));
            }
            api.createEndpoint("shop", URL);
            api.send("shop", "order.paid", "{}");
        })).containsExactly("CONSUMER_CREATED shop | name: Kettle", "EVENT_TYPE_ADDED order.paid | ", "ENDPOINT_CREATED " + URL + " | ");
        assertThat(entries().subList(0, 3)).extracting(entry -> entry.by().kind() + " " + entry.by().name()).containsOnly("API_KEY shop backend");

        assertThat(logged(() -> expect(200, api.put("/v1/event-types/order.paid", "{\"description\":\"Paid\",\"example\":{\"a\":1,\"b\":3}}"))))
                .containsExactly("EVENT_TYPE_CHANGED order.paid | ");
    }

    @Test
    void customersInThePortalAndTheOperatorAreNamedToo() {
        Api api = apiWithKey("test");
        api.createConsumer("shop");
        String endpoint = "/portal/endpoints/" + api.createEndpoint("shop", URL).id();
        List<String> links = logged(() -> {
            Page page = browser.submit("/app/consumers/shop", "/app/consumers/shop/portal-link", "hours", "24");
            Browser customer = new Browser(port);
            customer.get(page.find("http://localhost:8086(/portal/open/[\\w-]+)"));
            customer.submit(endpoint, endpoint + "/pause");
            assertThat(customer.get(endpoint).text()).contains("Paused").doesNotContain("/app/activity");
            assertThat(customer.get("/app/activity").asksToSignIn()).isTrue();
        });
        assertThat(links).hasSize(2).last().isEqualTo("ENDPOINT_PAUSED " + URL + " | ");
        assertThat(links.getFirst()).startsWith("PORTAL_LINK_CREATED shop | works until 20");
        assertThat(entries().getFirst().by()).extracting(Actor::kind, Actor::name).containsExactly(Actor.Kind.CUSTOMER, "shop");

        Api admin = new Api(port, Api.ADMIN_TOKEN);
        String limits = "/admin/tenants/" + owner.tenantId() + "/limits";
        List<String> operator = logged(() -> {
            expect(200, admin.put(limits, "{\"endpoints\":7,\"retentionDays\":3}"));
            expect(200, admin.put(limits, "{\"endpoints\":7,\"retentionDays\":3}"));
            assertThat(admin.post("/admin/password-resets", "{\"email\":\"" + owner.email() + "\"}").status()).isBetween(200, 201);
        });
        assertThat(operator).hasSize(2).last().isEqualTo("PASSWORD_LINK_CREATED " + owner.email() + " | ");
        assertThat(operator.getFirst()).startsWith("LIMITS_CHANGED  | endpoints: ").contains(" → 7; days of history: 30 → 3");
        assertThat(entries().getFirst().by()).isEqualTo(Actor.OPERATOR);
        assertThat(browser.get("/app/activity?by=OPERATOR").text()).contains("Changed the limits", "of this server").doesNotContain("Paused an endpoint");
    }

    @Test
    void whoeverSetsAPasswordWithALinkIsTheMember() {
        String link = expectLink(new Api(port, Api.ADMIN_TOKEN).post("/admin/password-resets", "{\"email\":\"" + owner.email() + "\"}"));

        assertThat(logged(() -> new Browser(port).submit(link, link, "password", "another long password")))
                .containsExactly("PASSWORD_CHANGED " + owner.email() + " | ");

        assertThat(entries().getFirst().by()).isEqualTo(owner.actor());
    }

    private static String expectLink(Api.Response response) {
        return response.json().get("url").asString().replace("http://localhost:8086", "");
    }

    @Test
    void theLogContainsNoSecrets() {
        Api api = apiWithKey("test");
        api.createConsumer("shop");
        Api.CreatedEndpoint endpoint = api.createEndpoint("shop", URL);
        String path = "/v1/consumers/shop/endpoints/" + endpoint.id();
        String renewed = api.post(path + "/rotate-secret", "{}").json().get("secret").asString();
        api.patch(path, "{\"template\":\"{\\\"token\\\":\\\"xoxb-very-secret\\\"}\"}");
        api.patch(path, "{\"headers\":{\"X-Key\":\"first-value\"}}");
        api.patch(path, "{\"headers\":{\"X-Key\":\"second-value\"}}");
        String key = api.post("/v1/api-keys", "{\"name\":\"another\"}").json().get("key").asString();
        String join = browser.submit("/app/team", "/app/team/invitations", "email", "a@example.com", "role", "VIEWER").find("/join/([\\w-]+)");
        String portal = browser.submit("/app/consumers/shop", "/app/consumers/shop/portal-link", "hours", "1").find("/portal/open/([\\w-]+)");

        String everything = jdbc.sql("select string_agg(activity::text, ' ') from activity where tenant_id = :id")
                .param("id", owner.tenantId()).query(String.class).single();

        assertThat(everything).contains("template added", "new value of X-Key", "SECRET_REPLACED", "MEMBER_INVITED", "PORTAL_LINK_CREATED")
                .doesNotContain(endpoint.secret(), renewed, key, join, portal, "xoxb-very-secret", "first-value", "second-value");
    }

    @Test
    void aChangeAndItsEntryHappenTogetherOrNotAtAll() {
        Api api = apiWithKey("test");
        jdbc.sql("alter table activity add constraint broken check (consumer_key is distinct from 'poison')").update();
        try {
            assertThat(api.put("/v1/consumers/poison", "{\"name\":\"\"}").status()).isEqualTo(500);
            assertThat(api.get("/v1/consumers/poison").status()).isEqualTo(404);
        } finally {
            jdbc.sql("alter table activity drop constraint broken").update();
        }
        assertThat(api.put("/v1/consumers/poison", "{\"name\":\"\"}").status()).isEqualTo(200);

        // a service that forgets the transaction notices it with its first call
        assertThatThrownBy(() -> log.add(owner.tenantId(), Action.KEY_REVOKED, null, "x", ""))
                .isInstanceOf(IllegalTransactionStateException.class);
    }

    @Test
    void theApiNeedsARightOfItsOwn() {
        Api api = apiWithKey("everything");
        api.createConsumer("shop");
        UUID endpoint = api.createEndpoint("shop", URL).id();
        Api reader = new Api(port, api.post("/v1/api-keys", "{\"name\":\"old report\",\"rights\":[\"READ\"]}").json().get("key").asString());
        Api auditor = new Api(port, api.post("/v1/api-keys", "{\"name\":\"auditor\",\"rights\":[\"ACTIVITY\"]}").json().get("key").asString());

        assertThat(expect(403, reader.get("/v1/activity")).text()).contains("the right ACTIVITY");
        expect(403, auditor.get("/v1/consumers"));
        JsonNode first = expect(200, auditor.get("/v1/activity?limit=2")).json();
        assertThat(first.at("/data/0/action").asString()).isEqualTo("KEY_CREATED");
        assertThat(first.at("/data/0/subject/name").asString()).isEqualTo("auditor");
        assertThat(first.at("/data/0/detail").asString()).isEqualTo("may only: Read the activity log");
        assertThat(first.at("/data/0/by/kind").asString()).isEqualTo("API_KEY");
        assertThat(first.at("/data/0/by/name").asString()).isEqualTo("everything");
        JsonNode second = auditor.get("/v1/activity?limit=2&cursor=" + first.get("nextCursor").asString()).json();
        assertThat(second.at("/data/0/action").asString()).isEqualTo("ENDPOINT_CREATED");
        assertThat(second.at("/data/0/consumer").asString()).isEqualTo("shop");

        assertThat(auditor.get("/v1/activity?subjectId=" + endpoint).json().get("data").size()).isEqualTo(1);
        assertThat(auditor.get("/v1/activity?consumer=shop").json().get("data").size()).isEqualTo(2);
        assertThat(auditor.get("/v1/activity?by=MEMBER").json().get("data").size()).isEqualTo(2);
        assertThat(auditor.get("/v1/activity?by=NOBODY").status()).isEqualTo(400);
        assertThat(auditor.get("/v1/activity?limit=0").status()).isEqualTo(400);
        assertThat(Api.newTenant(port).get("/v1/activity?subjectId=" + endpoint).json().get("data").size()).isZero();
    }

    @Test
    void thePageShowsFiftyAtOnceAndFindsWhatWasAskedFor() {
        Api api = apiWithKey("backend");
        for (int i = 0; i < 55; i++) {
            api.createConsumer("shop-" + i);
        }
        Page first = browser.get("/app/activity?by=API_KEY");
        assertThat(first.text()).contains("Created a consumer", ">shop-54<", ">shop-5<", "API key", "aria-current=\"page\">Activity",
                "here for 365 days").doesNotContain(">shop-4<", "Joined the team");
        Page second = browser.get(first.find("(/app/activity\\?[^\"]*cursor=[^\"]+)").replace("&amp;", "&"));
        assertThat(second.text()).contains(">shop-4<", ">shop-0<").doesNotContain(">shop-5<", "Joined the team");

        assertThat(browser.get("/app/activity?consumer=shop-7").text()).contains(">shop-7<", "value=\"shop-7\"").doesNotContain(">shop-8<");
        assertThat(browser.get("/app/activity?by=&consumer=%00nobody").text()).contains("Nobody has changed anything here.");
        assertThat(browser.get("/app/activity?by=KING").status()).isEqualTo(404);
        assertThat(browser.get("/app/consumers/shop-7").text()).contains("/app/activity?consumer=shop-7");
        assertThat(new Browser(port).get("/app/activity").asksToSignIn()).isTrue();
    }

    @Test
    void aNameCannotBecomeAPartOfThePage() {
        String evil = "<script>alert(1)</script>";
        browser.submit("/app/new-consumer", "/app/new-consumer", "key", "shop", "name", evil);
        browser.submit("/app/keys", "/app/keys", "name", evil, "access", "every");

        assertThat(browser.get("/app/activity").text()).contains("&lt;script&gt;alert(1)").doesNotContain(evil);
    }

    @Test
    void afterAYearAnEntryIsDeleted() {
        for (int days : List.of(364, 366)) {
            jdbc.sql("""
                            insert into activity (id, tenant_id, actor_kind, actor_name, action, subject, detail)
                            values (:id, :tenant, 'SYSTEM', 'SignalFerry', 'PLAN_CHANGED', :subject, '')""")
                    .param("id", Ids.lowestAt(Instant.now().minus(Duration.ofDays(days)))).param("tenant", owner.tenantId())
                    .param("subject", days + " days").update();
        }

        log.cleanUp();

        assertThat(entries()).extracting(entry -> entry.subject().name()).containsExactly(owner.email(), "364 days");
    }
}
