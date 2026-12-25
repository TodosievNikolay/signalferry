package io.github.todosievnikolay.signalferry.account;

import static io.github.todosievnikolay.signalferry.support.Browser.PASSWORD;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.Browser;
import io.github.todosievnikolay.signalferry.support.Browser.Page;
import io.github.todosievnikolay.signalferry.support.DashboardTest;
import io.github.todosievnikolay.signalferry.tenant.TenantService;
import java.time.Instant;
import java.util.List;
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
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/** An owner demands a second factor from the whole team. */
@DashboardTest
class RequiredSecondFactorIT {

    private static final String PAGE = "/app/account/second-factor";
    private static final String REQUIRE = "/app/team/second-factor/require";
    private static final String STOP = "/app/team/second-factor/stop-requiring";

    @LocalServerPort
    private int port;
    @Autowired
    private AccountService accounts;
    @Autowired
    private InvitationService invitations;
    @Autowired
    private TenantService tenants;
    @Autowired
    private JdbcClient jdbc;
    @Autowired
    @Qualifier("requestMappingHandlerMapping")
    private RequestMappingHandlerMapping mappings;
    private UUID tenant;
    private Person owner;

    /** Somebody with a browser and, after {@link #turnOn}, a phone. */
    private final class Person {

        private final String email;
        private final Browser browser = new Browser(port);
        private byte[] secret;

        private Person(String email) {
            this.email = email;
        }

        private Page turnOn() {
            Page setup = browser.submit(PAGE, PAGE + "/start", "password", PASSWORD);
            secret = SecondFactorIT.fromBase32(setup.find("<code>([A-Z2-7 ]+)</code>").replace(" ", ""));
            Page done = browser.submit(PAGE, PAGE + "/confirm", "code", code());
            assertThat(done.text()).contains("The second factor is on");
            return done;
        }

        /** What the phone shows. A code works once, and the next one of a real phone would come 30 seconds later. */
        private String code() {
            jdbc.sql("update second_factor set last_step = 0 where member_id = (select id from member where email = :email)")
                    .param("email", email).update();
            return Totp.code(secret, Totp.step(Instant.now()));
        }

        private boolean mustSetItUp() {
            return browser.get("/app").location().equals(PAGE);
        }
    }

    @BeforeEach
    void createAccount() {
        jdbc.sql("delete from throttle").update();
        owner = new Person(UUID.randomUUID() + "@example.com");
        tenant = accounts.signUp("Acme", owner.email, PASSWORD).tenantId();
        owner.browser.signIn(owner.email, PASSWORD);
    }

    private Person colleague(Role role) {
        Person person = new Person(role.name().toLowerCase() + "-" + UUID.randomUUID() + "@example.com");
        String link = invitations.invite(tenant, person.email, role).url().replaceFirst("https?://[^/]+", "");
        assertThat(person.browser.submit(link, link, "password", PASSWORD).location()).isEqualTo("/app");
        return person;
    }

    private void require() {
        owner.turnOn();
        assertThat(owner.browser.submit("/app/team", REQUIRE).location()).isEqualTo("/app/team");
    }

    /** Oldest first: what the log says about the demand and who has made it. */
    private List<String> logged() {
        return jdbc.sql("""
                        select actor_name || ' ' || action from activity
                        where tenant_id = :id and action in ('SECOND_FACTOR_REQUIRED', 'SECOND_FACTOR_OPTIONAL') order by id""")
                .param("id", tenant).query(String.class).list();
    }

    @Test
    void anOwnerNeedsOneBeforeDemandingItFromOthers() {
        colleague(Role.VIEWER);
        assertThat(owner.browser.get("/app/team").text()).contains("Turn on your own").doesNotContain("Require it from everybody");

        Page early = owner.browser.submit("/app/team", REQUIRE);

        assertThat(early.status()).isEqualTo(409);
        assertThat(early.text()).contains("Turn on your own second factor first.");
        assertThat(logged()).isEmpty();

        owner.turnOn();
        assertThat(owner.browser.get("/app/team").text()).contains("Require it from everybody", "1 of 2 has none yet.");
        owner.browser.submit("/app/team", REQUIRE);

        assertThat(owner.browser.get("/app/team").text()).contains("From now on, everybody in this team needs a second factor.",
                "1 of 2 has none yet.", "Stop requiring it");
        // the same once more changes nothing
        owner.browser.submit("/app/team", REQUIRE);
        assertThat(logged()).containsExactly(owner.email + " SECOND_FACTOR_REQUIRED");
    }

    @Test
    void nothingElseOpensWithoutOne() {
        Person editor = colleague(Role.EDITOR);
        Person secondOwner = colleague(Role.OWNER);
        assertThat(editor.mustSetItUp()).isFalse();

        // both are signed in already
        require();

        Set<String> open = new TreeSet<>();
        for (Person person : List.of(editor, secondOwner)) {
            open.clear();
            mappings.getHandlerMethods().forEach((route, handler) -> {
                String path = route.getPatternValues().iterator().next();
                if (!path.startsWith("/app")) {
                    return;
                }
                for (RequestMethod method : route.getMethodsCondition().getMethods()) {
                    String url = path.replace("{id}", UUID.randomUUID().toString()).replace("{consumer}", "shop").replace("{name}", "a.b");
                    Page answer = method == RequestMethod.GET ? person.browser.get(url)
                            : person.browser.submit(PAGE, url, "code", "x", "password", "x", "name", "x", "key", "x");
                    if (!answer.location().equals(PAGE)) {
                        open.add(method + " " + path);
                    }
                }
            });
            assertThat(open).containsExactly("GET " + PAGE, "POST " + PAGE + "/confirm", "POST " + PAGE + "/start");
        }

        Page page = editor.browser.get(PAGE);
        assertThat(page.text()).contains("Acme requires a second factor from everybody in the team.", "Sign out")
                .doesNotContain("href=\"/app/consumers\"", "href=\"/app/account\"");
        assertThat(editor.turnOn().text()).contains("href=\"/app\">I have saved them");
        assertThat(editor.mustSetItUp()).isFalse();
        assertThat(editor.browser.get("/app").text()).contains("href=\"/app/consumers\"");
        assertThat(editor.browser.get("/app/team").text()).contains("Everybody in it needs a second factor.")
                .doesNotContain("Stop requiring it");
        assertThat(secondOwner.mustSetItUp()).isTrue();
    }

    @Test
    void applicationsAndOtherTeamsNoticeNothing() {
        String key = tenants.createKey(tenant, "shop", null).key();
        Person stranger = new Person("stranger-" + owner.email);
        accounts.signUp("Stranger", stranger.email, PASSWORD);
        stranger.browser.signIn(stranger.email, PASSWORD);

        require();

        assertThat(new Api(port, key).get("/v1/consumers").status()).isEqualTo(200);
        assertThat(stranger.mustSetItUp()).isFalse();
    }

    @Test
    void whoeverJoinsLaterSetsItUpFirst() {
        String before = invitations.invite(tenant, "a-" + owner.email, Role.VIEWER).url().replaceFirst("https?://[^/]+", "");
        assertThat(new Browser(port).get(before).text()).doesNotContain("second factor");

        require();

        assertThat(new Browser(port).get(before).text()).contains("This team requires a second factor");
        Person viewer = colleague(Role.VIEWER);
        assertThat(viewer.mustSetItUp()).isTrue();
        viewer.turnOn();
        assertThat(viewer.browser.get("/app").status()).isEqualTo(200);
    }

    @Test
    void aNewPhoneIsPossibleAndOpensNothingInBetween() {
        require();
        Person editor = colleague(Role.EDITOR);
        editor.turnOn();
        assertThat(editor.browser.get(PAGE).text()).contains("Move to a new phone").doesNotContain("Turn off the second factor");

        Page off = editor.browser.submit(PAGE, PAGE + "/off", "code", editor.code());

        assertThat(off.location()).isEqualTo(PAGE);
        assertThat(editor.browser.get(PAGE).text()).contains("Now set up the new one.");
        assertThat(editor.mustSetItUp()).isTrue();
        editor.turnOn();
        assertThat(editor.mustSetItUp()).isFalse();
    }

    @Test
    void whoeverTheOperatorHelpedHasToSetItUpAgain() {
        require();
        Person editor = colleague(Role.EDITOR);
        editor.turnOn();

        new Api(port, Api.ADMIN_TOKEN).post("/admin/second-factor-resets", "{\"email\":\"" + editor.email + "\"}");

        assertThat(editor.mustSetItUp()).isTrue();
        assertThat(new Browser(port).signIn(editor.email, PASSWORD).get("/app/keys").location()).isEqualTo(PAGE);
    }

    @Test
    void endingTheDemandNeedsACode() {
        Person editor = colleague(Role.EDITOR);
        require();
        assertThat(editor.mustSetItUp()).isTrue();

        Page wrong = owner.browser.submit("/app/team", STOP, "code", "abcd-efgh");
        assertThat(wrong.status()).isEqualTo(422);
        assertThat(wrong.text()).contains("This code is wrong");
        assertThat(editor.mustSetItUp()).isTrue();

        assertThat(owner.browser.submit("/app/team", STOP, "code", owner.code()).location()).isEqualTo("/app/team");

        assertThat(owner.browser.get("/app/team").text()).contains("Nobody has to have a second factor any more.");
        assertThat(editor.mustSetItUp()).isFalse();
        // whoever has one keeps it
        assertThat(owner.browser.get("/app/account").text()).contains("On. Signing in asks for a code");
        assertThat(logged()).containsExactly(owner.email + " SECOND_FACTOR_REQUIRED", owner.email + " SECOND_FACTOR_OPTIONAL");
    }
}
