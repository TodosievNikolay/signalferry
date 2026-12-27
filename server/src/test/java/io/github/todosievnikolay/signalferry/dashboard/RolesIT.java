package io.github.todosievnikolay.signalferry.dashboard;

import static io.github.todosievnikolay.signalferry.support.Browser.PASSWORD;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.account.AccountService;
import io.github.todosievnikolay.signalferry.account.Member;
import io.github.todosievnikolay.signalferry.account.Role;
import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.Browser;
import io.github.todosievnikolay.signalferry.support.Browser.Page;
import io.github.todosievnikolay.signalferry.support.DashboardTest;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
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

/** Who may do what. */
@DashboardTest
class RolesIT {

    @LocalServerPort
    private int port;
    @Autowired
    private AccountService accounts;
    @Autowired
    private JdbcClient jdbc;
    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping mappings;
    private Member owner;
    private Browser ownersBrowser;

    @BeforeEach
    void createAccount() {
        jdbc.sql("delete from throttle").update();
        String email = UUID.randomUUID() + "@example.com";
        owner = accounts.signUp("Acme", email, PASSWORD);
        ownersBrowser = new Browser(port).signIn(email, PASSWORD);
    }

    private record Colleague(UUID id, Browser browser) {
    }

    private Colleague colleague(Role role) {
        String email = role.name().toLowerCase() + "-" + UUID.randomUUID() + "@example.com";
        String link = ownersBrowser.submit("/app/team", "/app/team/invitations", "email", email, "role", role.name())
                .find("http://localhost:8086(/join/[\\w-]+)");
        Browser browser = new Browser(port);
        assertThat(browser.get(link).text()).contains("You join as " + role.person());
        assertThat(browser.submit(link, link, "password", PASSWORD).location()).isEqualTo("/app");
        UUID id = accounts.list(owner.tenantId()).stream().filter(member -> member.email().equals(email)).findFirst().orElseThrow().id();
        return new Colleague(id, browser);
    }

    private Role roleOf(UUID memberId) {
        return accounts.list(owner.tenantId()).stream().filter(member -> member.id().equals(memberId)).findFirst().orElseThrow().role();
    }

    /** All actions that exist, so a new one cannot be forgotten here: it is an action for editors until this list changes. */
    private Set<String> actions() {
        return mappings.getHandlerMethods().entrySet().stream()
                .filter(entry -> entry.getValue().getBeanType().getPackage().equals(PageFrame.class.getPackage()))
                .filter(entry -> !entry.getKey().getMethodsCondition().getMethods().equals(Set.of(RequestMethod.GET)))
                .flatMap(entry -> entry.getKey().getPatternValues().stream())
                // the portal has no roles, see PortalIT
                .filter(path -> path.startsWith("/app")).collect(Collectors.toSet());
    }

    @Test
    void everyActionAsksForTheRightRole() {
        Set<String> forEverybody = Set.of("/app/account/confirmation", "/app/account/warnings", "/app/account/password",
                "/app/account/second-factor/start", "/app/account/second-factor/confirm",
                "/app/account/second-factor/recovery-codes", "/app/account/second-factor/off");
        Set<String> forOwners = Set.of("/app/keys", "/app/keys/{id}/revoke", "/app/team/invitations",
                "/app/team/invitations/{id}/withdraw", "/app/team/{id}/role", "/app/team/{id}/remove",
                "/app/team/second-factor/require", "/app/team/second-factor/stop-requiring");
        Browser editor = colleague(Role.EDITOR).browser();
        Browser viewer = colleague(Role.VIEWER).browser();
        Set<String> actions = actions();
        assertThat(actions).hasSizeGreaterThan(20).containsAll(forEverybody).containsAll(forOwners);

        assertThat(actions).allSatisfy(action -> {
            // nothing has this id, so an allowed action answers anything but 403
            String path = action.replace("{id}", UUID.randomUUID().toString()).replace("{consumer}", "nobody").replace("{name}", "a.b");
            Map<Browser, Boolean> allowed = Map.of(viewer, forEverybody.contains(action), editor, !forOwners.contains(action),
                    ownersBrowser, true);
            allowed.forEach((browser, expected) -> {
                Page answer = browser.submit("/app/account", path);
                assertThat(answer.status() != 403).as(action + " " + answer.status()).isEqualTo(expected);
            });
        });
    }

    @Test
    void aViewerSeesEverythingAndNoButtonThatFails() {
        Api api = new Api(port, ownersBrowser.submit("/app/keys", "/app/keys", "name", "test", "access", "every").find("<code>(sf_[^<]+)</code>"));
        api.createConsumer("shop");
        Api.expect(200, api.put("/v1/event-types/order.paid", "{}"));
        String endpoint = "/app/consumers/shop/endpoints/" + api.createEndpoint("shop", "https://example.com/hooks").id();
        String source = "/app/consumers/shop/sources/" + Api.expect(201, api.post("/v1/consumers/shop/sources",
                "{\"name\":\"stripe\",\"sender\":\"STRIPE\"}")).json().at("/source/id").asString();
        String delivery = "/app/deliveries/" + api.deliveryOf(api.send("shop", "a.b", "{\"total\":1}")).get("id").asString();
        Browser viewer = colleague(Role.VIEWER).browser();
        Browser editor = colleague(Role.EDITOR).browser();

        for (String path : List.of("/app", "/app/consumers", "/app/consumers/shop", endpoint, source, "/app/deliveries", delivery,
                "/app/events", "/app/keys", "/app/team", "/app/activity", "/app/notices")) {
            Page page = viewer.get(path);
            assertThat(page.status()).as(path).isEqualTo(200);
            assertThat(page.text()).as(path).doesNotContainPattern("method=\"post\"(?! *><input type=\"hidden\" name=\"_csrf\"[^>]*><button type=\"submit\">Sign out)")
                    .doesNotContain("/app/new-consumer", "/endpoints/new", "/sources/new", "/events/new", "/edit\"");
        }
        assertThat(viewer.get(delivery).text()).contains("total");
        for (String form : List.of("/app/new-consumer", "/app/consumers/shop/endpoints/new", "/app/consumers/shop/sources/new", endpoint + "/edit",
                endpoint + "/headers", endpoint + "/template", endpoint + "/conditions", "/app/events/new", "/app/events/order.paid/edit")) {
            Page page = viewer.get(form);
            assertThat(page.status()).as(form).isEqualTo(403);
            assertThat(page.text()).contains("Not with your role", "only editors and owners");
            assertThat(editor.get(form).status()).as(form).isEqualTo(200);
        }
        assertThat(editor.get("/app/keys").text()).contains("Only an owner can create and revoke keys.").doesNotContain("/revoke\"");
        assertThat(editor.get("/app/team").text()).contains("Only an owner can change the team.").doesNotContain("/remove\"", "/role\"");
        assertThat(editor.submit(endpoint, endpoint + "/pause").location()).isEqualTo(endpoint);
    }

    @Test
    void aNewRoleCountsAtOnceWithoutSigningInAgain() {
        Colleague colleague = colleague(Role.VIEWER);
        assertThat(colleague.browser().get("/app/new-consumer").status()).isEqualTo(403);

        assertThat(ownersBrowser.submit("/app/team", "/app/team/" + colleague.id() + "/role", "role", "OWNER").location())
                .isEqualTo("/app/team");
        assertThat(colleague.browser().submit("/app/keys", "/app/keys", "name", "mine", "access", "every").status()).isEqualTo(200);

        ownersBrowser.submit("/app/team", "/app/team/" + colleague.id() + "/role", "role", "EDITOR");
        assertThat(colleague.browser().submit("/app/account", "/app/keys", "name", "mine").status()).isEqualTo(403);
        assertThat(ownersBrowser.submit("/app/team", "/app/team/" + colleague.id() + "/role", "role", "KING").status()).isEqualTo(404);
        assertThat(roleOf(colleague.id())).isEqualTo(Role.EDITOR);
    }

    @Test
    void aTeamAlwaysKeepsAnOwner() throws Exception {
        Page own = ownersBrowser.submit("/app/team", "/app/team/" + owner.id() + "/role", "role", "VIEWER");
        assertThat(own.status()).isEqualTo(409);
        assertThat(own.text()).contains("Ask another owner to do it.");

        for (int round = 0; round < 10; round++) {
            Colleague other = colleague(Role.OWNER);
            Member second = new Member(other.id(), owner.tenantId(), "second");
            // both at the same moment
            Callable<Void> first = () -> {
                accounts.changeRole(owner, second.id(), Role.VIEWER);
                return null;
            };
            Callable<Void> back = () -> {
                accounts.changeRole(second, owner.id(), Role.VIEWER);
                return null;
            };
            List<Future<Void>> results;
            try (ExecutorService threads = Executors.newFixedThreadPool(2)) {
                results = threads.invokeAll(List.of(first, back));
            }
            assertThat(results).filteredOn(result -> result.state() == Future.State.SUCCESS).hasSize(1);
            assertThat(accounts.list(owner.tenantId())).filteredOn(member -> member.role() == Role.OWNER).hasSize(1);
            jdbc.sql("update member set role = case when id = :owner then 'OWNER' else 'VIEWER' end where tenant_id = :id")
                    .param("owner", owner.id()).param("id", owner.tenantId()).update();
        }
    }

    @Test
    void theOperatorInvitesOwners() {
        String answer = new Api(port, Api.ADMIN_TOKEN).post("/admin/tenants/" + owner.tenantId() + "/invitations",
                "{\"email\":\"new-" + owner.email() + "\"}").json().get("role").asString();

        assertThat(answer).isEqualTo("OWNER");
    }
}
