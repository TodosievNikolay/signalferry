package io.github.todosievnikolay.signalferry.dashboard;

import static io.github.todosievnikolay.signalferry.support.Browser.PASSWORD;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.account.AccountService;
import io.github.todosievnikolay.signalferry.support.Api;
import io.github.todosievnikolay.signalferry.support.Browser;
import io.github.todosievnikolay.signalferry.support.Browser.Page;
import io.github.todosievnikolay.signalferry.support.DashboardTest;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;

@DashboardTest
class SourcePagesIT {

    private static final String CONSUMER = "/app/consumers/shop";
    private static final String NEW = CONSUMER + "/sources/new";

    @LocalServerPort
    private int port;
    @Autowired
    private AccountService accounts;
    private Browser browser;
    private Api api;

    @BeforeEach
    void createAccount() {
        String email = UUID.randomUUID() + "@example.com";
        accounts.signUp("Acme", email, PASSWORD);
        browser = new Browser(port).signIn(email, PASSWORD);
        api = new Api(port, browser.submit("/app/keys", "/app/keys", "name", "test", "access", "every").find("<code>(sf_[^<]+)</code>"));
        api.createConsumer("shop");
    }

    private Page add(String sender, String name) {
        return browser.submit(NEW, NEW, "sender", sender, "name", name);
    }

    @Test
    void aProgramThatCannotSignGetsASecretAddress() {
        assertThat(browser.get(CONSUMER).text()).contains("Webhooks of GitHub, Stripe and others can come in here", NEW);
        Page created = add("OTHER", "backup");
        assertThat(created.status()).isEqualTo(200);
        assertThat(created.text()).contains("Copy it now.", "Idempotency-Key").doesNotContain("Payload URL");
        String address = created.find("<code>http://localhost:8086(/in/[\\w-]+/[\\w-]+)</code>");
        String page = created.find("(" + CONSUMER + "/sources/[\\w-]+)\">I have saved it");

        Page before = browser.get(page);
        assertThat(before.text()).contains("Nothing received yet", "data-live=\"2000\"", "backup.…", "The end of it is secret").doesNotContain(address, "{secret}");

        api.createEndpoint("shop", "https://example.com/hook", "backup.*");
        String message = new Api(port, null).post(address, "{\"event\":\"done\"}").json().get("id").asString();
        api.post("/v1/consumers/shop/messages", "{\"eventType\":\"backup\",\"payload\":{}}");
        Page after = browser.get(page);
        assertThat(after.text()).contains("Receiving", ">backup.done<", ">1 endpoint<").doesNotContain("<td>backup</td>", "data-live");
        assertThat(after.find("/app/deliveries/([\\w-]{36})")).isEqualTo(api.deliveryOf(UUID.fromString(message)).get("id").asString());
        assertThat(browser.get(CONSUMER).text()).contains("Receiving", ">backup</a>", "Another program");

        Page renewed = browser.submit(page, page + "/secret");
        assertThat(renewed.text()).contains("New address").doesNotContain(address);
        assertThat(new Api(port, null).post(address, "{}").status()).isEqualTo(401);
        assertThat(browser.get(page).text()).contains("Last request refused", "the secret at the end of the address is missing or wrong");

        assertThat(browser.submit(page, page + "/delete").location()).isEqualTo(CONSUMER);
        assertThat(browser.get(CONSUMER).text()).contains("Source deleted.", "Add a source");
        assertThat(browser.get(page).status()).isEqualTo(404);
    }

    @Test
    void gitHubNeedsAnAddressAndASecret() {
        Page created = add("GITHUB", "");

        assertThat(created.text()).contains("Payload URL", "application/json", "green check mark");
        assertThat(created.find("id=\"secret\"><code>([\\w-]{43})<")).isNotBlank();
        Page page = browser.get(created.find("(" + CONSUMER + "/sources/[\\w-]+)\">I have saved it"));
        assertThat(page.text()).contains("<small>GitHub</small>", "github.…", "Create a new secret").doesNotContain("name=\"secret\"");
    }

    @Test
    void stripeShowsItsSecretOnlyWhenItKnowsTheAddress() {
        String page = add("STRIPE", " payments ").location();
        Page waiting = browser.get(page);
        assertThat(waiting.text()).contains("Two steps are left.", "Secret missing", "1. Enter this address at the sender", "2. Enter its secret here",
                "http://localhost:8086/in/" + page.substring(page.lastIndexOf('/') + 1)).doesNotContain("Latest events", "Replace the secret");

        Page wrong = browser.submit(page, page + "/secret", "secret", "sk_test_very_wrong");
        assertThat(wrong.status()).isEqualTo(422);
        assertThat(wrong.text()).contains("The signing secret of Stripe starts with whsec_.").doesNotContain("sk_test_very_wrong");
        assertThat(browser.submit(page, page + "/secret").status()).isEqualTo(422);

        assertThat(browser.submit(page, page + "/secret", "secret", " whsec_the-right-one ").location()).isEqualTo(page);
        Page ready = browser.get(page);
        assertThat(ready.text()).contains("Secret saved.", "Nothing received yet", "Replace the secret").doesNotContain("whsec_the-right-one");
        // a mistake opens the form again
        assertThat(browser.submit(page, page + "/secret", "secret", "nonsense with spaces").text()).contains("<details open=\"open\">");
    }

    @Test
    void mistakesInTheForm() {
        add("GITHUB", "");

        for (Map.Entry<String[], String> wrong : Map.of(new String[] {"GITHUB", ""}, "already has a source with the name github",
                new String[] {"OTHER", " "}, "Give it a name", new String[] {"STRIPE", "a.b"}, "1 to 50 letters, digits").entrySet()) {
            Page page = add(wrong.getKey()[0], wrong.getKey()[1]);
            assertThat(page.status()).isEqualTo(422);
            assertThat(page.text()).contains(wrong.getValue()).containsPattern("value=\"" + wrong.getKey()[0] + "\" checked");
        }
        assertThat(add("NOBODY", "x").status()).isEqualTo(404);
        assertThat(api.get("/v1/consumers/shop/sources").json().get("data").size()).isEqualTo(1);
    }

    @Test
    void anEndpointCanChooseEverythingFromASource() {
        add("GITHUB", "");
        String form = CONSUMER + "/endpoints/new";
        assertThat(browser.get(form).text()).contains("github.* is everything that comes in through the source github.");

        Api.expect(200, api.put("/v1/event-types/order.paid", "{}"));

        assertThat(browser.get(form).text()).contains("value=\"github.*\"", "Everything that comes in through this source", "value=\"order.paid\"");
    }

    /** With and without a list of events, because the form is another one then. */
    @Test
    void whoeverSeesThatEventsGoNowhereIsOneClickFromAnEndpointForThem() {
        Page created = add("OTHER", "backup");
        String address = created.find("<code>http://localhost:8086(/in/[\\w-]+/[\\w-]+)</code>");
        String page = created.find("(" + CONSUMER + "/sources/[\\w-]+)\">I have saved it");
        assertThat(browser.get(page).text()).doesNotContain("went nowhere");
        Api.expect(200, new Api(port, null).post(address, "{\"event\":\"done\"}"));

        Page ignored = browser.get(page);
        assertThat(ignored.text()).contains("The last one went nowhere.", "No endpoint has chosen it");
        String form = ignored.find("href=\"(" + CONSUMER + "/endpoints/new\\?[^\"]+)\"");
        assertThat(browser.get(form).text()).contains("value=\"backup.*\"");
        Api.expect(200, api.put("/v1/event-types/order.paid", "{}"));
        assertThat(browser.get(form).text()).containsPattern("value=\"some\" checked").containsPattern("value=\"backup.\\*\" checked")
                .doesNotContainPattern("value=\"order.paid\" checked");

        api.createEndpoint("shop", "https://example.com/hook", "backup.*");
        Api.expect(200, new Api(port, null).post(address, "{\"event\":\"done\"}"));
        Page received = browser.get(page);
        assertThat(received.text()).contains(">1 endpoint<").doesNotContain("went nowhere");
        // the second event came within a minute, and the time above the list must not be older
        assertThat(received.find("Last event</dt><dd><time datetime=\"([^\"]+)")).isEqualTo(received.find("(?s)<tbody>.*?<time datetime=\"([^\"]+)"));
    }

    @Test
    void customersDoNotSeeSources() {
        add("GITHUB", "");
        Browser customer = new Browser(port);
        customer.get(browser.submit(CONSUMER, CONSUMER + "/portal-link", "hours", "1").find("http://localhost:8086(/portal/open/[\\w-]+)"));

        assertThat(customer.get("/portal").text()).doesNotContain("Sources", "/sources/");
        for (String path : List.of("/portal/sources/new", NEW)) {
            assertThat(customer.get(path).status()).as(path).isNotEqualTo(200);
        }
    }
}
