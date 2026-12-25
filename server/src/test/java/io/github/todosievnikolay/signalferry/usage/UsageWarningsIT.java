package io.github.todosievnikolay.signalferry.usage;

import static org.assertj.core.api.Assertions.assertThat;

import io.github.todosievnikolay.signalferry.account.AccountService;
import io.github.todosievnikolay.signalferry.account.Member;
import io.github.todosievnikolay.signalferry.support.Browser;
import io.github.todosievnikolay.signalferry.support.MailServer;
import io.github.todosievnikolay.signalferry.support.MailTest;
import io.github.todosievnikolay.signalferry.support.TestDatabase;
import io.github.todosievnikolay.signalferry.tenant.LimitService;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.stream.Stream;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.TestPropertySource;

/** With the plans of a real hosted installation: Free has 50,000 messages, Pro 500,000. The test plays the scheduler. */
@MailTest
@ActiveProfiles({"hosted", "test"})
@TestPropertySource(properties = "signalferry.plans-contact=plans@example.com")
class UsageWarningsIT {

    private static final MailServer SERVER = MailTest.SERVER;

    @Autowired
    private UsageWarnings warnings;
    @Autowired
    private AccountService accounts;
    @Autowired
    private LimitService limits;
    @Autowired
    private JdbcClient jdbc;
    private String email;
    private Member member;

    @BeforeEach
    void createTeam() {
        TestDatabase.deleteTenants(jdbc);
        jdbc.sql("delete from throttle").update();
        email = UUID.randomUUID() + "@example.com";
        member = accounts.signUp("Acme", email, Browser.PASSWORD);
        confirmed(true);
        SERVER.await(email, 1);
    }

    private void confirmed(boolean confirmed) {
        jdbc.sql("update member set email_confirmed_at = case when :confirmed then now() end where id = :id")
                .param("confirmed", confirmed).param("id", member.id()).update();
    }

    private void used(int messages) {
        jdbc.sql("""
                        insert into message_count values (:id, date_trunc('month', now() at time zone 'UTC')::date, 0, :messages)
                        on conflict (tenant_id, month, slot) do update set messages = excluded.messages""")
                .param("id", member.tenantId()).param("messages", messages).update();
    }

    /** What waits for the mail server and what has reached it, without the one about signing up. */
    private int emails() {
        warnings.send();
        org.awaitility.Awaitility.await().until(() -> jdbc.sql("select count(*) from mail").query(Integer.class).single() == 0);
        return SERVER.mailsTo(email).size() - 1;
    }

    @Test
    void theOwnersHearTwiceInAMonth() {
        used(39_999);
        assertThat(emails()).isZero();

        used(42_600);
        assertThat(emails()).isEqualTo(1);
        MailServer.Mail almost = SERVER.mailsTo(email).getLast();
        assertThat(almost.subject()).startsWith("85% of the messages of ").endsWith(" are used up");
        assertThat(almost.text()).contains("Acme has sent 42,600 messages in ", "50,000 are included.",
                "When all of them are used up, SignalFerry refuses new messages until 1 ",
                "Your usage and the plans: http://localhost:8086/app/usage");
        used(49_999);
        assertThat(emails()).isEqualTo(1);

        used(50_000);
        assertThat(emails()).isEqualTo(2);
        MailServer.Mail all = SERVER.mailsTo(email).getLast();
        assertThat(all.subject()).startsWith("The messages of ").endsWith(" are used up");
        assertThat(all.text()).contains("SIGNALFERRY REFUSES NEW MESSAGES until 1 ");
        assertThat(emails()).isEqualTo(2);
    }

    @Test
    void aLargerPlanStartsAnew() {
        used(60_000);
        assertThat(emails()).isEqualTo(1);

        limits.changePlan(member.tenantId(), "pro");
        assertThat(emails()).isEqualTo(1);
        used(700_000);
        assertThat(emails()).isEqualTo(2);
        assertThat(SERVER.mailsTo(email).getLast().text()).contains("Acme has sent 700,000 messages", "Nothing is refused")
                .doesNotContain("REFUSES");
    }

    @Test
    void onlyOwnersWithAConfirmedAddressGetItAndNobodyMissesIt() {
        String editor = UUID.randomUUID() + "@example.com";
        jdbc.sql("""
                        insert into member (id, tenant_id, email, role, password_hash, email_confirmed_at)
                        select uuidv7(), tenant_id, :email, 'EDITOR', password_hash, now() from member""").param("email", editor).update();
        accounts.setWantsWarnings(member, false);
        confirmed(false);
        used(50_000);
        assertThat(emails()).isZero();

        confirmed(true);
        assertThat(emails()).as("also without wanting emails about endpoints").isEqualTo(1);
        assertThat(SERVER.mailsTo(editor)).isEmpty();
    }

    @Test
    void severalNodesSendOneEmail() {
        used(50_000);

        CompletableFuture.allOf(Stream.generate(() -> CompletableFuture.runAsync(warnings::send)).limit(6)
                .toArray(CompletableFuture[]::new)).join();

        assertThat(emails()).isEqualTo(1);
    }
}
