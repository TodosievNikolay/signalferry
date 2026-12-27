package io.github.todosievnikolay.signalferry.dashboard;

import static io.github.todosievnikolay.signalferry.support.Browser.PASSWORD;
import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.account.AccountService;
import io.github.todosievnikolay.signalferry.message.NoticeType;
import io.github.todosievnikolay.signalferry.support.Browser;
import io.github.todosievnikolay.signalferry.support.Browser.Page;
import io.github.todosievnikolay.signalferry.support.DashboardTest;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.util.HtmlUtils;

/** From "Turn on" to a channel that understands the notices. */
@DashboardTest
class NoticePagesIT {

    private static final String PAGE = "/app/notices";

    @LocalServerPort
    private int port;
    @Autowired
    private AccountService accounts;
    @Autowired
    private JdbcClient jdbc;
    private Browser team;
    private String consumer;
    private String form;

    @BeforeEach
    void createAccount() {
        jdbc.sql("delete from throttle").update();
        String email = UUID.randomUUID() + "@example.com";
        accounts.signUp("Acme", email, PASSWORD);
        team = new Browser(port).signIn(email, PASSWORD);
    }

    private void turnOn() {
        form = team.submit(PAGE, PAGE + "/on").location();
        assertThat(form).matches("/app/consumers/signalferry-notices-[0-9a-f]{10}/endpoints/new");
        consumer = form.replace("/endpoints/new", "");
    }

    @Test
    void aChannelNeedsTwoStepsAndNoTemplate() {
        assertThat(team.get("/app/account").text()).contains("href=\"" + PAGE + "\"");
        String off = team.get(PAGE).text();
        assertThat(off).contains("Turn on").doesNotContain("Turn off", "Where they go");
        NoticeType.list().forEach(type -> assertThat(off).contains(type.name(), HtmlUtils.htmlEscape(type.description())));

        turnOn();
        assertThat(team.get(form).text()).contains("Notices are on. Now say where they should go.", "a channel in Slack or Discord",
                "value=\"signalferry.*\"", "value=\"signalferry.endpoint.disabled\"");
        assertThat(team.get(PAGE).text()).contains("Nowhere yet.", "Turn off");

        String endpoint = team.submit(form, form, "url", "https://discord.com/api/webhooks/1/x", "description", "").location();
        assertThat(endpoint).startsWith(consumer + "/endpoints/").doesNotEndWith("/new");
        assertThat(team.get(endpoint).text()).contains("Send a test event, and it appears in Discord.", "made by a template",
                "Example of signalferry.endpoint.failing").doesNotContain("does not understand");
        String template = HtmlUtils.htmlUnescape(team.get(endpoint + "/template").text());
        assertThat(template).contains("{{ data.text ?? data.message }}\\n{{ data.link }}",
                "2 endpoints at example.com keep failing.", "\\n- Harbour Coffee (shop-42)\\n- Kettle & Co (shop-23)\\nhttps://signalferry.example.com/app/problems");
        assertThat(team.get(PAGE).text()).contains("https://discord.com/api/webhooks/1/x").doesNotContain("Nowhere yet.");

        // even the short test is a text that Discord accepts
        String test = team.submit(endpoint, endpoint + "/test").location();
        assertThat(HtmlUtils.htmlUnescape(team.get(test).text())).contains("\"content\": \"This is a test event from SignalFerry.\\n\"");
    }

    @Test
    void aServerOfTheirOwnGetsASecretLikeEveryOther() {
        turnOn();
        Page created = team.submit(form, form, "url", "https://example.com/notices", "description", "", "events", "some",
                "eventTypes", "signalferry.endpoint.disabled");
        assertThat(created.status()).isEqualTo(200);
        assertThat(created.text()).contains("Endpoint created", "whsec_");
        assertThat(jdbc.sql("select template is null from endpoint where id = :id::uuid").param("id", created.find("/endpoints/([\\w-]{36})"))
                .query(Boolean.class).single()).isTrue();
    }

    @Test
    void theConsumerIsTheTeamAndNoCustomer() {
        turnOn();
        assertThat(team.submit(PAGE, PAGE + "/on").location()).as("it is on already").isEqualTo(form);
        assertThat(team.get(consumer).text()).contains("This consumer is your own team", "It also turns notices off.")
                .doesNotContain("Create a link by hand", "Add a source");

        assertThat(team.submit(PAGE, PAGE + "/off").location()).isEqualTo(PAGE);
        assertThat(team.get(PAGE).text()).contains("Notices are off.", "Turn on");
        assertThat(team.get(consumer).status()).isEqualTo(404);
        assertThat(team.submit(PAGE, PAGE + "/off").location()).as("from a page that was opened before").isEqualTo(PAGE);
    }
}
