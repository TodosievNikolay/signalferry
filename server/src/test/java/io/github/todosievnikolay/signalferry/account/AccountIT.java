package io.github.todosievnikolay.signalferry.account;

import static io.github.todosievnikolay.signalferry.support.Browser.PASSWORD;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.Browser;
import io.github.todosievnikolay.signalferry.support.Browser.Page;
import io.github.todosievnikolay.signalferry.support.DashboardTest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Getting into the dashboard, and above all: not getting in. */
@DashboardTest
class AccountIT {

    @LocalServerPort
    private int port;
    @Autowired
    private AccountService accounts;
    @Autowired
    private Throttle throttle;
    @Autowired
    private JdbcClient jdbc;
    private String email;
    private Member owner;

    @BeforeEach
    void createAccount() {
        // all tests come from the same address
        jdbc.sql("delete from throttle").update();
        email = UUID.randomUUID() + "@example.com";
        owner = accounts.signUp("Acme", email, PASSWORD);
    }

    private Browser signedIn() {
        return new Browser(port).signIn(email, PASSWORD);
    }

    @Test
    void signingUpCreatesACompanyAndOpensItsDashboard() {
        Browser browser = new Browser(port);
        String address = "New." + email;

        Page answer = browser.submit("/signup", "/signup", "company", " Fjord Commerce ", "email", address, "password", PASSWORD);

        assertThat(answer.location()).isEqualTo("/app");
        assertThat(browser.get("/app").text()).contains("Send your first webhook", ">Fjord Commerce</a>");
        // the spelling of the address does not matter later
        assertThat(new Browser(port).signIn(" " + address.toUpperCase() + " ", PASSWORD).get("/app").status()).isEqualTo(200);
    }

    @Test
    void signingUpExplainsMistakesAndKeepsWhatWasTyped() {
        Browser browser = new Browser(port);

        Page wrong = browser.submit("/signup", "/signup", "company", "Kettle", "email", "nobody", "password", "short");
        Page taken = browser.submit("/signup", "/signup", "company", "Kettle", "email", email, "password", PASSWORD);

        assertThat(wrong.status()).isEqualTo(422);
        assertThat(wrong.text()).contains("This is not an email address.", "Use at least 12 characters.",
                "value=\"Kettle\"", "value=\"nobody\"").doesNotContain("value=\"short\"");
        assertThat(taken.status()).isEqualTo(422);
        assertThat(taken.text()).contains("There is already an account with this email address.");
        assertThat(jdbc.sql("select count(*) from tenant where name = 'Kettle'").query(Integer.class).single()).isZero();
    }

    @Test
    void aWrongPasswordAndAnUnknownAddressLookTheSame() {
        Browser browser = new Browser(port);

        assertThat(browser.submit("/login", "/login", "email", email, "password", "wrong password").location())
                .isEqualTo("/login?wrong");
        assertThat(browser.submit("/login", "/login", "email", "nobody@example.com", "password", PASSWORD).location())
                .isEqualTo("/login?wrong");
        assertThat(browser.get("/login?wrong").text()).contains("Wrong email address or password.");
        assertThat(browser.get("/app").asksToSignIn()).isTrue();
    }

    @Test
    void afterTooManyGuessesEvenTheRightPasswordHasToWait() {
        IntStream.range(0, Throttle.TRIES_PER_ACCOUNT).forEach(i -> throttle.allowSignIn(email, "127.0.0.1"));

        Page answer = new Browser(port).submit("/login", "/login", "email", email, "password", PASSWORD);

        assertThat(answer.location()).isEqualTo("/login?throttled");
        assertThat(new Browser(port).get("/login?throttled").text()).contains("Too many tries.");
        // nobody can lock out the owner from somewhere else
        assertThat(throttle.allowSignIn(email, "192.0.2.7")).isTrue();
        jdbc.sql("update throttle set window_ends_at = now()").update();
        assertThat(signedIn().get("/app").status()).isEqualTo(200);
    }

    @Test
    void oneAddressCannotTryManyAccounts() {
        List<Boolean> answers = IntStream.rangeClosed(0, Throttle.TRIES_PER_ADDRESS)
                .mapToObj(i -> throttle.allowSignIn("user" + i + "@example.com", "2001:db8:1:1::" + Integer.toHexString(i)))
                .toList();

        assertThat(answers.subList(0, Throttle.TRIES_PER_ADDRESS)).containsOnly(true);
        assertThat(answers.getLast()).isFalse();
        assertThat(throttle.allowSignIn("user@example.com", "2001:db8:1:2::1")).isTrue();
    }

    @Test
    void visitorsAreSentToTheLoginAndThenToThePageTheyWanted() {
        Browser browser = new Browser(port);

        assertThat(browser.get("/app/team").asksToSignIn()).isTrue();
        Page answer = browser.submit("/login", "/login", "email", email, "password", PASSWORD);

        assertThat(answer.location()).startsWith("/app/team");
        assertThat(browser.get("/login").location()).isEqualTo("/app");
    }

    @Test
    void visitorsLeaveNothingInTheDatabase() {
        Browser browser = new Browser(port);
        int before = sessions();

        browser.get("/login");
        browser.get("/app");
        browser.get("/signup");

        assertThat(sessions()).isEqualTo(before);
        assertThat(browser.cookies()).doesNotContainKey("SF_SESSION");
    }

    @Test
    void cookiesAreOutOfReachForScriptsAndOtherWebsites() {
        Browser browser = new Browser(port);

        Page login = browser.get("/login");
        Page answer = browser.submit("/login", "/login", "email", email, "password", PASSWORD);

        assertThat(login.raw().headers().allValues("Set-Cookie")).isNotEmpty()
                .allSatisfy(cookie -> assertThat(cookie).contains("HttpOnly", "SameSite=Lax"));
        assertThat(answer.raw().headers().allValues("Set-Cookie")).anySatisfy(cookie ->
                assertThat(cookie).startsWith("SF_SESSION=").contains("HttpOnly", "SameSite=Lax"));
    }

    @ParameterizedTest
    @ValueSource(strings = {"/login", "/app", "/app/nothing"})
    void pagesForbidForeignScriptsAndFrames(String path) {
        assertThat(signedIn().get(path).raw().headers().firstValue("Content-Security-Policy")).hasValueSatisfying(
                policy -> assertThat(policy).contains("default-src 'none'", "script-src 'self'", "frame-ancestors 'none'")
                        .doesNotContain("unsafe"));
    }

    @Test
    void aFormOfAnotherWebsiteIsRefused() {
        Browser browser = signedIn();

        Page forged = browser.forge("/app/keys", "name", "forged");

        assertThat(forged.status()).isEqualTo(403);
        assertThat(forged.text()).contains("This form is too old");
        assertThat(browser.get("/app/keys").text()).doesNotContain("forged");
        assertThat(new Browser(port).forge("/login", "email", email, "password", PASSWORD).location())
                .isEqualTo("/login?expired");
    }

    @Test
    void theSessionIsWorthlessForTheApiAndAnApiKeyForTheDashboard() {
        Browser browser = signedIn();
        String cookie = "SF_SESSION=" + browser.cookies().get("SF_SESSION");
        Api anonymous = new Api(port, null);

        assertThat(anonymous.send("GET", "/v1/consumers", null, Map.of("Cookie", cookie)).status()).isEqualTo(401);
        assertThat(anonymous.send("PUT", "/v1/consumers/x", "{}", Map.of("Cookie", cookie)).status()).isEqualTo(401);
        assertThat(Api.newTenant(port).get("/app").status()).isEqualTo(302);
    }

    @Test
    void signingOutEndsTheSessionItselfAndNotOnlyTheCookie() {
        Browser browser = signedIn();
        String stolen = browser.cookies().get("SF_SESSION");

        assertThat(browser.submit("/app", "/logout").location()).isEqualTo("/login?out");

        assertThat(browser.get("/login?out").text()).contains("You are signed out.");
        Browser thief = new Browser(port);
        thief.cookies().put("SF_SESSION", stolen);
        assertThat(thief.get("/app").asksToSignIn()).isTrue();
    }

    @Test
    void aNewPasswordEndsAllOtherSessions() {
        Browser here = signedIn();
        Browser elsewhere = signedIn();
        String next = "another long password";

        Page wrong = here.submit("/app/account", "/app/account/password", "current", "not my password", "next", next);
        Page tooShort = here.submit("/app/account", "/app/account/password", "current", PASSWORD, "next", "short");
        assertThat(wrong.status()).isEqualTo(422);
        assertThat(wrong.text()).contains("The current password is wrong.");
        assertThat(tooShort.text()).contains("Use at least 12 characters.");
        assertThat(elsewhere.get("/app").status()).isEqualTo(200);

        assertThat(here.submit("/app/account", "/app/account/password", "current", PASSWORD, "next", next).status())
                .isEqualTo(302);

        assertThat(here.get("/app/account").text()).contains("Password changed.");
        assertThat(elsewhere.get("/app").asksToSignIn()).isTrue();
        assertThat(new Browser(port).submit("/login", "/login", "email", email, "password", PASSWORD).location())
                .isEqualTo("/login?wrong");
        assertThat(new Browser(port).signIn(email, next).get("/app").status()).isEqualTo(200);
    }

    @Test
    void anInvitationWorksOnceAndARemovedMemberIsOutAtOnce() {
        Browser ownersBrowser = signedIn();
        String colleague = "colleague-" + email;
        String link = invite(ownersBrowser, colleague);
        Browser browser = new Browser(port);

        assertThat(browser.get(link).text()).contains("Join Acme", colleague);
        assertThat(browser.submit(link, link, "password", "short").text()).contains("Use at least 12 characters.");
        assertThat(browser.submit(link, link, "password", PASSWORD).location()).isEqualTo("/app");
        assertThat(browser.get("/app/team").text()).contains(email, colleague);
        assertThat(new Browser(port).get(link).status()).isEqualTo(404);

        UUID id = accounts.credentials(colleague).orElseThrow().member().id();
        assertThat(ownersBrowser.submit("/app/team", "/app/team/" + owner.id() + "/remove").status()).isEqualTo(409);
        assertThat(ownersBrowser.submit("/app/team", "/app/team/" + id + "/remove").location()).isEqualTo("/app/team");

        assertThat(browser.get("/app").asksToSignIn()).isTrue();
        assertThat(new Browser(port).submit("/login", "/login", "email", colleague, "password", PASSWORD).location())
                .isEqualTo("/login?wrong");
    }

    @Test
    void invitationsEnd() {
        Browser browser = signedIn();
        String withdrawn = invite(browser, "a-" + email);
        String expired = invite(browser, "b-" + email);
        String id = browser.get("/app/team").find("<td class=\"email\">a-[\\s\\S]*?invitations/([0-9a-f-]{36})/withdraw");

        browser.submit("/app/team", "/app/team/invitations/" + id + "/withdraw");
        assertThat(new Browser(port).get(withdrawn).status()).isEqualTo(404);
        assertThat(new Browser(port).get(expired).status()).isEqualTo(200);

        jdbc.sql("update invitation set expires_at = now() where tenant_id = :id").param("id", owner.tenantId()).update();
        assertThat(new Browser(port).get(expired).status()).isEqualTo(404);
        assertThat(browser.get("/app/team").text()).doesNotContain("Open invitation");
    }

    @Test
    void anInvitationForSomebodyElseDoesNotTouchTheOwnAccount() {
        Browser browser = signedIn();
        String link = invite(browser, "colleague-" + email);

        assertThat(browser.get(link).text()).contains("but you are signed in as", "Sign out first");
        assertThat(browser.submit("/app", link, "password", PASSWORD).location()).isEqualTo(link);
        assertThat(accounts.list(owner.tenantId())).hasSize(1);
        assertThat(browser.submit("/app/team", "/app/team/invitations", "role", "EDITOR", "email", email).text())
                .contains("There is already an account with this email address.");
        assertThat(browser.submit("/app/team", "/app/team/invitations", "role", "EDITOR", "email", "no address").text())
                .contains("This is not an email address.");
    }

    @Test
    void withoutAMailServerTheOperatorHelpsWhoeverForgotThePassword() {
        Browser elsewhere = signedIn();
        assertThat(elsewhere.get("/app/account").text()).doesNotContain("Tell me when an endpoint", "is not confirmed yet");
        Page page = new Browser(port).get("/forgot-password");
        assertThat(page.text()).contains("This server sends no email.").doesNotContain("<form");
        Api operator = new Api(port, Api.ADMIN_TOKEN);

        assertThat(operator.post("/admin/password-resets", "{\"email\":\"nobody@example.com\"}").status()).isEqualTo(404);
        assertThat(operator.post("/admin/password-resets", "{\"email\":\"nobody\"}").status()).isEqualTo(400);
        assertThat(Api.newTenant(port).post("/admin/password-resets", "{\"email\":\"" + email + "\"}").status()).isEqualTo(401);
        Api.Response answer = operator.post("/admin/password-resets", "{\"email\":\"" + email.toUpperCase() + "\"}");
        assertThat(answer.status()).isEqualTo(201);
        String link = answer.json().get("url").asString().replace("http://localhost:8086", "");

        assertThat(new Browser(port).submit(link, link, "password", "another long password").location()).isEqualTo("/login?reset");
        assertThat(elsewhere.get("/app").asksToSignIn()).isTrue();
        assertThat(new Browser(port).signIn(email, "another long password").get("/app").status()).isEqualTo(200);
        // the operator had the link first, so it proves nothing about the address
        assertThat(jdbc.sql("select email_confirmed_at is null from member where id = :id").param("id", owner.id())
                .query(Boolean.class).single()).isTrue();
    }

    /** Somebody who signs in while a colleague removes them gets a session after all sessions were ended. */
    @Test
    void aSessionWithoutAMemberIsWorthless() {
        Browser browser = signedIn();
        jdbc.sql("delete from member where id = :id").param("id", owner.id()).update();
        int before = sessions();

        assertThat(browser.get("/app").location()).isEqualTo("/login?expired");
        assertThat(sessions()).isEqualTo(before - 1);
    }

    private static String invite(Browser browser, String email) {
        return browser.submit("/app/team", "/app/team/invitations", "role", "EDITOR", "email", email).find("http://localhost:8086(/join/[\\w-]+)");
    }

    private int sessions() {
        return jdbc.sql("select count(*) from dashboard_session").query(Integer.class).single();
    }
}
