package io.github.todosievnikolay.signalferry.endpoint;

import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.todosievnikolay.signalferry.account.AccountService;
import io.github.todosievnikolay.signalferry.account.Member;
import io.github.todosievnikolay.signalferry.consumer.ConsumerService;
import io.github.todosievnikolay.signalferry.support.Browser;
import io.github.todosievnikolay.signalferry.support.MailServer;
import io.github.todosievnikolay.signalferry.support.MailTest;
import io.github.todosievnikolay.signalferry.support.TestDatabase;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;

/** The defaults: a warning after one day, and at most one email per hour. The test itself plays the scheduler. */
@MailTest
class EndpointWarningsIT {

    private static final MailServer SERVER = MailTest.SERVER;

    @Autowired
    private EndpointWarnings warnings;
    @Autowired
    private EndpointService endpoints;
    @Autowired
    private ConsumerService consumers;
    @Autowired
    private AccountService accounts;
    @Autowired
    private JdbcClient jdbc;
    private String email;
    private Member member;

    @BeforeEach
    void createTeam() {
        TestDatabase.deleteTenants(jdbc);
        jdbc.sql("delete from throttle").update();
        email = UUID.randomUUID() + "@example.com";
        member = team("Acme", email);
    }

    private Member team(String company, String address) {
        Member created = accounts.signUp(company, address, Browser.PASSWORD);
        jdbc.sql("update member set email_confirmed_at = now() where id = :id").param("id", created.id()).update();
        consumers.put(created.tenantId(), "shop-42", "Harbour Coffee");
        SERVER.await(address, 1);
        return created;
    }

    private UUID endpoint(String path) {
        return endpoints.create(member.tenantId(), "shop-42", "https://example.com/" + path, "", List.of()).endpoint().id();
    }

    private void failing(UUID endpoint, String since) {
        jdbc.sql("update endpoint set consecutive_failures = 9, failing_since = now() - :since::interval where id = :id")
                .param("since", since).param("id", endpoint).update();
    }

    private void switchedOff(UUID endpoint) {
        jdbc.sql("update endpoint set status = 'DISABLED', status_reason = 'the receiver answered 410 Gone' where id = :id")
                .param("id", endpoint).update();
    }

    private void anHourLater() {
        jdbc.sql("update tenant set warned_at = warned_at - interval '61 minutes'").update();
        warnings.send();
        await().until(() -> jdbc.sql("select count(*) from mail").query(Integer.class).single() == 0);
    }

    private int emails() {
        return SERVER.mailsTo(email).size() - 1;
    }

    @Test
    void oneEmailTellsEverythingThatHappened() {
        UUID gone = endpoint("gone");
        switchedOff(gone);
        failing(endpoint("down"), "25 hours");
        failing(endpoint("just-now"), "23 hours");
        endpoint("fine");

        warnings.send();

        MailServer.Mail mail = SERVER.await(email, 2);
        assertThat(mail.subject()).isEqualTo("An endpoint was switched off");
        assertThat(mail.text()).contains("endpoints of Acme",
                "https://example.com/gone (consumer shop-42)\n  Reason: the receiver answered 410 Gone\n"
                        + "  http://localhost:8086/app/consumers/shop-42/endpoints/" + gone,
                "https://example.com/down (consumer shop-42)\n  Failing since ",
                "stop these emails in your account: http://localhost:8086/app/account")
                .doesNotContain("just-now", "fine");
    }

    @Test
    void everyOutageIsReportedOnce() {
        UUID endpoint = endpoint("down");
        failing(endpoint, "25 hours");
        warnings.send();
        assertThat(SERVER.await(email, 2).subject()).isEqualTo("An endpoint keeps failing");

        anHourLater();
        assertThat(emails()).isEqualTo(1);

        switchedOff(endpoint);
        anHourLater();
        anHourLater();
        assertThat(emails()).isEqualTo(2);
        assertThat(SERVER.mailsTo(email).getLast().subject()).isEqualTo("An endpoint was switched off");

        endpoints.update(member.tenantId(), "shop-42", endpoint,
                EndpointService.Changes.to(EndpointStatus.ACTIVE));
        anHourLater();
        assertThat(emails()).isEqualTo(2);
        failing(endpoint, "2 days");
        anHourLater();
        assertThat(emails()).isEqualTo(3);
    }

    @Test
    void newsWithinAnHourWaitForTheNextEmail() {
        failing(endpoint("first"), "25 hours");
        warnings.send();
        SERVER.await(email, 2);
        failing(endpoint("second"), "25 hours");
        failing(endpoint("third"), "25 hours");

        warnings.send();
        assertThat(jdbc.sql("select count(*) from mail").query(Integer.class).single()).isZero();
        anHourLater();

        MailServer.Mail mail = SERVER.await(email, 3);
        assertThat(mail.subject()).isEqualTo("2 endpoints keep failing");
        assertThat(mail.text()).contains("/second", "/third").doesNotContain("/first");
    }

    @Test
    void aLongListIsCut() {
        for (int i = 0; i < 25; i++) {
            failing(endpoint("e" + i), "2 days");
        }

        warnings.send();

        assertThat(SERVER.await(email, 2).text()).contains("And 5 more, see http://localhost:8086/app/consumers");
    }

    @Test
    void whatAPersonHasSwitchedOffIsNoNews() {
        UUID endpoint = endpoint("off");
        failing(endpoint, "2 days");
        endpoints.update(member.tenantId(), "shop-42", endpoint,
                EndpointService.Changes.to(EndpointStatus.PAUSED));

        warnings.send();

        assertThat(jdbc.sql("select count(*) from endpoint where reported is not null").query(Integer.class).single()).isZero();
    }

    @Test
    void onlyConfirmedMembersOfTheSameTeamGetIt() {
        String stranger = "stranger-" + email;
        team("Kettle", stranger);
        jdbc.sql("update member set email_confirmed_at = null where id = :id").param("id", member.id()).update();
        failing(endpoint("down"), "2 days");

        warnings.send();
        assertThat(jdbc.sql("select count(*) from tenant where warned_at is not null").query(Integer.class).single()).isZero();

        // it is not lost: whoever confirms the address later hears about it
        jdbc.sql("update member set email_confirmed_at = now() where id = :id").param("id", member.id()).update();
        warnings.send();
        SERVER.await(email, 2);
        assertThat(SERVER.mailsTo(stranger)).hasSize(1);
    }
}
