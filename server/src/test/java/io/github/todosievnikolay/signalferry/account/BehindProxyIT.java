package io.github.todosievnikolay.signalferry.account;

import static io.github.todosievnikolay.signalferry.support.Browser.PASSWORD;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.support.Browser;
import io.github.todosievnikolay.signalferry.support.Browser.Page;
import io.github.todosievnikolay.signalferry.support.DashboardTest;
import java.util.Map;
import java.util.UUID;
import java.util.stream.IntStream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;

/** On a public server: a proxy accepts https and passes the requests on with http, see docker-compose.server.yml. */
@DashboardTest
@TestPropertySource(properties = {"server.forward-headers-strategy=native",
        "signalferry.dashboard.public-url=https://hooks.example.com"})
class BehindProxyIT {

    private static final String VISITOR = "198.51.100.7";

    @LocalServerPort
    private int port;
    @Autowired
    private AccountService accounts;
    @Autowired
    private Throttle throttle;
    @Autowired
    private JdbcClient jdbc;
    private String email;

    @BeforeEach
    void createAccount() {
        jdbc.sql("delete from throttle").update();
        email = UUID.randomUUID() + "@example.com";
        accounts.signUp("Acme", email, PASSWORD);
    }

    /** @param forwardedFor what the proxy writes: the address that it has seen comes last */
    private Browser visitor(String forwardedFor) {
        return new Browser(port, Map.of("X-Forwarded-For", forwardedFor, "X-Forwarded-Proto", "https",
                "X-Forwarded-Host", "hooks.example.com"));
    }

    @Test
    void theBrowserNeverLeavesHttps() {
        Browser browser = visitor(VISITOR);

        Page login = browser.get("/login");
        Page signedIn = browser.submit("/login", "/login", "email", email, "password", PASSWORD);

        assertThat(login.raw().headers().firstValue("Strict-Transport-Security")).isPresent();
        assertThat(login.raw().headers().allValues("Set-Cookie")).isNotEmpty().allMatch(cookie -> cookie.contains("Secure"));
        assertThat(signedIn.raw().headers().allValues("Set-Cookie")).anyMatch(cookie -> cookie.startsWith("SF_SESSION="))
                .allMatch(cookie -> cookie.contains("Secure"));
        assertThat(signedIn.location()).isEqualTo("/app");
        // relative, or with the address that the visitor knows
        assertThat(signedIn.raw().headers().firstValue("Location").orElseThrow()).doesNotContain("http:", "localhost");
        assertThat(browser.get("/app").status()).isEqualTo(200);
    }

    @Test
    void guessesCountForTheVisitorAndNotForTheProxy() {
        IntStream.range(0, Throttle.TRIES_PER_ACCOUNT).forEach(i -> throttle.allowSignIn(email, VISITOR));

        assertThat(signIn(visitor(VISITOR)).location()).isEqualTo("/login?throttled");
        // what a visitor sends as X-Forwarded-For comes before the address that the proxy has seen
        assertThat(signIn(visitor("203.0.113.9, " + VISITOR)).location()).isEqualTo("/login?throttled");
        assertThat(signIn(visitor("203.0.113.9")).location()).isEqualTo("/app");
    }

    private Page signIn(Browser browser) {
        return browser.submit("/login", "/login", "email", email, "password", PASSWORD);
    }
}
