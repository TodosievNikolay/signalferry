package io.github.todosievnikolay.signalferry.account;

import static io.github.todosievnikolay.signalferry.support.Browser.PASSWORD;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.Browser;
import io.github.todosievnikolay.signalferry.support.Browser.Page;
import io.github.todosievnikolay.signalferry.support.DashboardTest;
import java.time.Instant;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The password alone must open nothing any more. */
@DashboardTest
class SecondFactorIT {

    private static final String PAGE = "/app/account/second-factor";

    @LocalServerPort
    private int port;
    @Autowired
    private AccountService accounts;
    @Autowired
    private SecondFactors secondFactors;
    @Autowired
    private JdbcClient jdbc;
    private String email;
    private Member member;
    private Browser browser;
    private byte[] secret;

    @BeforeEach
    void createAccount() {
        jdbc.sql("delete from throttle").update();
        email = UUID.randomUUID() + "@example.com";
        member = accounts.signUp("Acme", email, PASSWORD);
        browser = new Browser(port).signIn(email, PASSWORD);
    }

    /** What the app on the phone shows. A code works once, so a test that needs several goes on in time. */
    private String appCode(int stepsAhead) {
        return Totp.code(secret, Totp.step(Instant.now()) + stepsAhead);
    }

    private Page setUp() {
        Page page = browser.submit(PAGE, PAGE + "/start", "password", PASSWORD);
        secret = fromBase32(page.find("<code>([A-Z2-7 ]+)</code>").replace(" ", ""));
        return page;
    }

    private List<String> turnOn() {
        setUp();
        Page page = browser.submit(PAGE, PAGE + "/confirm", "code", appCode(0));
        assertThat(page.text()).contains("The second factor is on");
        // the next code of the test would come 30 seconds later
        jdbc.sql("update second_factor set last_step = 0 where member_id = :id").param("id", member.id()).update();
        return List.of(page.find("<code>([a-z0-9\\s-]+)</code>").split("\\s+"));
    }

    /** Newest first: what the log says about the second factor and who has done it. */
    private List<String> logged() {
        return jdbc.sql("""
                        select actor_name || ' ' || action from activity
                        where tenant_id = :id and subject_id = :member and action <> 'MEMBER_JOINED' order by id desc""")
                .param("id", member.tenantId()).param("member", member.id()).query(String.class).list();
    }

    private Browser halfSignedIn() {
        Browser other = new Browser(port);
        assertThat(other.submit("/login", "/login", "email", email, "password", PASSWORD).location()).isEqualTo("/login/code");
        return other;
    }

    static byte[] fromBase32(String text) {
        byte[] bytes = new byte[text.length() * 5 / 8];
        long buffer = 0;
        int bits = 0;
        int next = 0;
        for (char c : text.toCharArray()) {
            buffer = buffer << 5 | "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567".indexOf(c);
            bits += 5;
            if (bits >= 8) {
                bits -= 8;
                bytes[next++] = (byte) (buffer >> bits);
            }
        }
        return bytes;
    }

    @Test
    void theAppIsSetUpWithTheFirstCode() {
        Browser elsewhere = new Browser(port).signIn(email, PASSWORD);
        assertThat(browser.submit(PAGE, PAGE + "/start", "password", "wrong password").text())
                .contains("The current password is wrong.");

        Page page = setUp();

        String uri = "otpauth://totp/SignalFerry:" + email.replace("@", "%40") + "?secret=" + Totp.base32(secret) + "&issuer=SignalFerry";
        assertThat(page.text()).contains(uri.replace("&", "&amp;"));
        assertThat(QrCodeTest.read(new QrCode(Integer.parseInt(page.find("viewBox=\"0 0 (\\d+) \\1\" width=\"220\"")),
                page.find("fill=\"#000\"[^>]* d=\"(M[^\"]+)\"")))).isEqualTo(uri);
        // nobody is asked for a code before the app is known to work
        assertThat(new Browser(port).signIn(email, PASSWORD).get("/app").status()).isEqualTo(200);
        Page wrong = browser.submit(PAGE, PAGE + "/confirm", "code", "000000".equals(appCode(0)) ? "000001" : "000000");
        assertThat(wrong.status()).isEqualTo(422);
        assertThat(wrong.text()).contains("This code is wrong").doesNotContain("<svg class=\"qr\"");

        Page done = browser.submit(PAGE, PAGE + "/confirm", "code", " " + appCode(0).replaceAll("(...)(...)", "$1 $2"));

        assertThat(done.text()).contains("The second factor is on", "Save these recovery codes now.");
        assertThat(browser.get("/app/account").text()).contains("On. Signing in asks for a code");
        assertThat(browser.get("/app/team").find("<td class=\"wide\">(On|Off)</td>")).isEqualTo("On");
        assertThat(elsewhere.get("/app").asksToSignIn()).isTrue();
        assertThat(browser.submit("/app", PAGE + "/start", "password", PASSWORD).status()).isEqualTo(409);
        assertThat(jdbc.sql("select position(:secret in secret) from second_factor where member_id = :id")
                .param("secret", secret).param("id", member.id()).query(Integer.class).single()).isZero();
    }

    @Test
    void aSetupHasToBeFinishedInTime() {
        setUp();
        jdbc.sql("update second_factor set created_at = now() - interval '2 hours' where member_id = :id")
                .param("id", member.id()).update();

        Page late = browser.submit(PAGE, PAGE + "/confirm", "code", appCode(0));

        assertThat(late.status()).isEqualTo(409);
        assertThat(late.text()).contains("This setup has ended.");
        assertThat(secondFactors.isActive(member.id())).isFalse();
    }

    @Test
    void thePasswordAloneOpensNothing() {
        turnOn();
        Browser half = halfSignedIn();

        for (String page : List.of("/app", "/app/keys", "/app/account", PAGE, "/app/deliveries")) {
            assertThat(half.get(page).location()).as(page).isEqualTo("/login/code");
        }
        for (String action : List.of("/app/keys", "/app/account/password", PAGE + "/off", PAGE + "/start", "/app/new-consumer")) {
            assertThat(half.submit("/login/code", action, "name", "x", "key", "x", "code", "x", "password", PASSWORD,
                    "current", PASSWORD, "next", "another long password").location()).as(action).isEqualTo("/login/code");
        }
        assertThat(jdbc.sql("select count(*) from api_key where tenant_id = :id").param("id", member.tenantId())
                .query(Integer.class).single()).isZero();
        assertThat(new Api(port, half.cookies().get("SF_SESSION")).get("/v1/consumers").status()).isEqualTo(401);
        // the half session is no member for the public pages either
        assertThat(half.get("/login").text()).contains("<h1>Sign in</h1>");
    }

    @Test
    void theCodeOpensThePageThatWasWanted() {
        turnOn();
        Browser other = new Browser(port);
        other.get("/app/team");
        other.submit("/login", "/login", "email", email, "password", PASSWORD);
        String before = other.cookies().get("SF_SESSION");

        Page wrong = other.submit("/login/code", "/login/code", "code", "12345");
        Page right = other.submit("/login/code", "/login/code", "code", appCode(0));

        assertThat(wrong.status()).isEqualTo(422);
        assertThat(wrong.text()).contains("This code is wrong");
        assertThat(right.location()).startsWith("/app/team");
        assertThat(other.get("/app/team").text()).contains(email);
        assertThat(other.cookies().get("SF_SESSION")).isNotEqualTo(before);
        assertThat(other.get("/login/code").location()).isEqualTo("/login");
    }

    @Test
    void aCodeWorksOnceEvenAtTheSameMoment() throws Exception {
        turnOn();
        String code = appCode(0);
        List<Callable<SecondFactors.Check>> tries = Collections.nCopies(8, () -> secondFactors.check(member.id(), code));

        List<SecondFactors.Check> answers;
        try (ExecutorService threads = Executors.newFixedThreadPool(8)) {
            answers = threads.invokeAll(tries).stream().map(Future::resultNow).toList();
        }

        assertThat(answers).containsOnlyOnce(SecondFactors.Check.RIGHT);
        // the next one works, and then an older one does not any more
        assertThat(secondFactors.check(member.id(), appCode(1))).isEqualTo(SecondFactors.Check.RIGHT);
        assertThat(secondFactors.check(member.id(), appCode(-1))).isEqualTo(SecondFactors.Check.WRONG);
    }

    @Test
    void aRecoveryCodeReplacesThePhoneOnce() {
        List<String> codes = turnOn();
        assertThat(codes).hasSize(SecondFactors.RECOVERY_CODES).doesNotHaveDuplicates()
                .allMatch(code -> code.matches("[a-z2-9]{4}(-[a-z2-9]{4}){3}"));

        assertThat(halfSignedIn().submit("/login/code", "/login/code", "code", codes.getFirst()).location()).isEqualTo("/app");
        assertThat(halfSignedIn().submit("/login/code", "/login/code", "code", codes.getFirst()).status()).isEqualTo(422);
        // typed from paper
        String typed = codes.getLast().replace('-', ' ').toUpperCase();
        assertThat(halfSignedIn().submit("/login/code", "/login/code", "code", typed).location()).isEqualTo("/app");
        assertThat(browser.get(PAGE).text()).contains("8 left");

        Page renewed = browser.submit(PAGE, PAGE + "/recovery-codes", "code", appCode(0));

        assertThat(renewed.text()).contains("New recovery codes");
        assertThat(browser.get(PAGE).text()).contains("10 left");
        assertThat(logged()).containsExactly(email + " RECOVERY_CODES_REPLACED", email + " SECOND_FACTOR_ON");
        assertThat(secondFactors.check(member.id(), codes.get(1))).isEqualTo(SecondFactors.Check.WRONG);
        assertThat(secondFactors.check(member.id(), renewed.find("<code>([a-z2-9-]+)"))).isEqualTo(SecondFactors.Check.RIGHT);
    }

    @Test
    void recoveryCodesOfOthersDoNotWork() {
        List<String> codes = turnOn();
        Member stranger = accounts.signUp("Stranger", "stranger-" + email, PASSWORD);

        assertThat(secondFactors.check(stranger.id(), codes.getFirst())).isEqualTo(SecondFactors.Check.WRONG);
        assertThat(secondFactors.check(member.id(), codes.getFirst())).isEqualTo(SecondFactors.Check.RIGHT);
    }

    @Test
    void guessingCodesEndsForADayButNotForTheOwnerOfTheRecoveryCodes() {
        List<String> codes = turnOn();
        String wrong = List.of("000000", "111111", "222222", "333333").stream()
                .filter(code -> Totp.find(secret, code, Instant.now()).isEmpty()
                        && Totp.find(secret, code, Instant.now().plusSeconds(30)).isEmpty()).findFirst().orElseThrow();
        for (int i = 0; i < Throttle.CODES_PER_MEMBER; i++) {
            // a right code in between, for example of the real member, must not give the guesser new tries
            if (i == 5) {
                assertThat(secondFactors.check(member.id(), appCode(0))).isEqualTo(SecondFactors.Check.RIGHT);
            }
            assertThat(secondFactors.check(member.id(), wrong)).isEqualTo(SecondFactors.Check.WRONG);
        }

        Page answer = halfSignedIn().submit("/login/code", "/login/code", "code", appCode(1));

        assertThat(answer.status()).isEqualTo(422);
        assertThat(answer.text()).contains("Too many wrong codes.");
        assertThat(browser.submit(PAGE, PAGE + "/off", "code", appCode(1)).text()).contains("Too many wrong codes.");
        assertThat(halfSignedIn().submit("/login/code", "/login/code", "code", codes.getFirst()).location()).isEqualTo("/app");
    }

    @Test
    void turningItOffNeedsACodeToo() {
        turnOn();

        Page wrong = browser.submit(PAGE, PAGE + "/off", "code", "abcd-efgh");
        assertThat(wrong.status()).isEqualTo(422);
        assertThat(wrong.text()).contains("This code is wrong");
        assertThat(browser.submit(PAGE, PAGE + "/off", "code", appCode(0)).location()).isEqualTo("/app/account");

        assertThat(browser.get("/app/account").text()).contains("The second factor is off.");
        assertThat(logged()).containsExactly(email + " SECOND_FACTOR_OFF", email + " SECOND_FACTOR_ON");
        assertThat(new Browser(port).signIn(email, PASSWORD).get("/app").status()).isEqualTo(200);
        assertThat(jdbc.sql("select count(*) from recovery_code where member_id = :id").param("id", member.id())
                .query(Integer.class).single()).isZero();
    }

    @Test
    void halfASessionEnds() {
        turnOn();
        Browser before = halfSignedIn();
        browser.submit("/app/account", "/app/account/password", "current", PASSWORD, "next", "another long password");
        // whoever used the old password has to start again
        assertThat(before.get("/login/code").asksToSignIn()).isTrue();

        Browser forgotten = new Browser(port);
        forgotten.submit("/login", "/login", "email", email, "password", "another long password");
        browser.submit(PAGE, PAGE + "/off", "code", appCode(0));
        assertThat(forgotten.submit("/login/code", "/login/code", "code", appCode(1)).location()).isEqualTo("/login?expired");
        assertThat(forgotten.get("/app").location()).isEqualTo("/login");
        assertThat(new HalfSignedIn(member, Instant.now().minusSeconds(11 * 60)).hasEnded()).isTrue();
        assertThat(new HalfSignedIn(member, Instant.now().minusSeconds(9 * 60)).hasEnded()).isFalse();
    }

    @Test
    void theOperatorHelpsWhoeverLostEverything() {
        turnOn();
        Api operator = new Api(port, Api.ADMIN_TOKEN);
        String body = "{\"email\":\"" + email + "\"}";

        assertThat(Api.newTenant(port).post("/admin/second-factor-resets", body).status()).isEqualTo(401);
        assertThat(operator.post("/admin/second-factor-resets", "{\"email\":\"nobody@example.com\"}").status()).isEqualTo(404);
        assertThat(operator.post("/admin/second-factor-resets", body).status()).isEqualTo(204);
        assertThat(operator.post("/admin/second-factor-resets", body).status()).isEqualTo(404);

        assertThat(logged()).containsExactly("Operator SECOND_FACTOR_OFF", email + " SECOND_FACTOR_ON");
        assertThat(new Browser(port).signIn(email, PASSWORD).get("/app").status()).isEqualTo(200);
    }

    @Test
    void aSessionIsNotEnoughToGuessThePassword() {
        for (int i = 0; i < Throttle.PASSWORD_CHECKS_PER_MEMBER; i++) {
            browser.submit(PAGE, i % 2 == 0 ? PAGE + "/start" : "/app/account/password", "password", "wrong password",
                    "current", "wrong password", "next", "another long password");
        }

        assertThat(browser.submit(PAGE, PAGE + "/start", "password", PASSWORD).text()).contains("Too many tries.");
        assertThat(browser.submit("/app/account", "/app/account/password", "current", PASSWORD, "next", "another long password")
                .text()).contains("Too many tries.");
    }
}
