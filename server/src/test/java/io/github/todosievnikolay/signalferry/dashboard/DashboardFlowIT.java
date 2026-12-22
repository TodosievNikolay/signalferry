package io.github.todosievnikolay.signalferry.dashboard;

import static io.github.todosievnikolay.signalferry.support.Browser.PASSWORD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.todosievnikolay.signalferry.account.AccountService;
import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.Browser;
import io.github.todosievnikolay.signalferry.support.Receiver;
import io.github.todosievnikolay.signalferry.support.ServerTest;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;

/** From a click in the dashboard to the answer of a real receiver. */
@ServerTest
class DashboardFlowIT {

    @LocalServerPort
    private int port;
    @Autowired
    private AccountService accounts;

    @Test
    void aTestEventShowsEveryAttemptWithTheAnswer() {
        String email = UUID.randomUUID() + "@example.com";
        accounts.signUp("Acme", email, PASSWORD);
        Browser browser = new Browser(port).signIn(email, PASSWORD);
        browser.submit("/app/new-consumer", "/app/new-consumer", "key", "shop", "name", "");
        try (Receiver receiver = new Receiver()) {
            receiver.behave((exchange, number) -> {
                byte[] answer = (number == 1 ? "<b>database down</b>" : "thank you").getBytes(StandardCharsets.UTF_8);
                exchange.sendResponseHeaders(number == 1 ? 500 : 200, answer.length);
                exchange.getResponseBody().write(answer);
            });
            String form = "/app/consumers/shop/endpoints/new";
            String endpoint = browser.submit(form, form, "url", receiver.url(), "description", "", "eventTypes", "")
                    .find("/app/consumers/shop/endpoints/[0-9a-f-]{36}");

            String delivery = browser.submit(endpoint, endpoint + "/test").location();

            await().atMost(Duration.ofSeconds(8)).untilAsserted(() ->
                    assertThat(browser.get(delivery).text()).contains("The receiver accepted it at attempt 2."));
            assertThat(browser.get(delivery).text()).contains("HTTP 500", "&lt;b&gt;database down&lt;/b&gt;", "HTTP 200", "thank you")
                    .doesNotContain("<b>database", "data-live");
            assertThat(receiver.requests()).hasSize(2);
            assertThat(browser.get("/app").text()).contains("0% of the delivered ones needed only one attempt.");
        }
    }

    /** Sign-up is off by default. */
    @Test
    void theOperatorInvitesTheFirstMember() {
        Api admin = new Api(port, Api.ADMIN_TOKEN);
        String tenant = admin.post("/admin/tenants", "{\"name\":\"Fjord\"}").json().get("id").asString();
        String path = "/admin/tenants/" + tenant + "/invitations";
        String email = UUID.randomUUID() + "@example.com";
        Browser browser = new Browser(port);

        assertThat(browser.get("/signup").status()).isEqualTo(404);
        assertThat(browser.submit("/login", "/signup", "company", "x", "email", email, "password", PASSWORD).status()).isEqualTo(404);
        assertThat(browser.get("/login").text()).doesNotContain("Create an account");

        Api.Response invitation = Api.expect(201, admin.post(path, "{\"email\":\"" + email + "\"}"));
        String link = invitation.json().get("url").asString().replace("http://localhost:8086", "");
        assertThat(browser.submit(link, link, "password", PASSWORD).location()).isEqualTo("/app");
        assertThat(browser.get("/app").text()).contains(">Fjord</a>");

        assertThat(admin.post(path, "{\"email\":\"" + email + "\"}").status()).isEqualTo(409);
        assertThat(admin.post(path, "{\"email\":\"nobody\"}").status()).isEqualTo(400);
        assertThat(admin.post("/admin/tenants/" + UUID.randomUUID() + "/invitations", "{\"email\":\"a@b.c\"}").status()).isEqualTo(404);
        assertThat(Api.newTenant(port).post(path, "{\"email\":\"a@b.c\"}").status()).isEqualTo(401);
    }
}
