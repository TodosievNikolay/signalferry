package io.github.todosievnikolay.signalferry.mail;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;

import io.github.todosievnikolay.signalferry.config.SignalFerryProperties;
import io.github.todosievnikolay.signalferry.config.SignalFerryProperties.Mail.Security;
import io.github.todosievnikolay.signalferry.support.MailServer;
import io.github.todosievnikolay.signalferry.support.MailTest;
import io.github.todosievnikolay.signalferry.support.TestProperties;
import jakarta.mail.MessagingException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.transaction.support.TransactionTemplate;

@MailTest
class MailSenderIT {

    private static final MailServer SERVER = MailTest.SERVER;

    @Autowired
    private Mails mails;
    @Autowired
    private JdbcClient jdbc;
    @Autowired
    private TransactionTemplate transactions;
    private String recipient;

    @BeforeEach
    void chooseRecipient() {
        jdbc.sql("delete from mail").update();
        recipient = UUID.randomUUID() + "@example.com";
    }

    @AfterEach
    void repairServer() {
        SERVER.behave();
    }

    private void send(String to, String subject, String text) {
        transactions.executeWithoutResult(status -> mails.send(to, subject, text, Duration.ofDays(1)));
    }

    @Test
    void anEmailArrivesAsItWasWritten() {
        String text = "Zażółć gęślą jaźń\n\n.a line with a dot\n" + "long ".repeat(400) + "\n";

        send(recipient, "Größe & Käse", text);

        MailServer.Mail mail = SERVER.await(recipient, 1);
        assertThat(mail.subject()).isEqualTo("Größe & Käse");
        assertThat(mail.text().strip()).isEqualTo(text.strip());
        assertThat(mail.header("From")).isEqualTo("SignalFerry <hooks@signalferry.test>");
        assertThat(mail.header("Auto-Submitted")).isEqualTo("auto-generated");
        assertThat(mail.header("Message-ID")).endsWith("@signalferry.test>");
        // the name of this computer is nobody's business
        assertThat(SERVER.commands()).contains("EHLO signalferry.test");
        await().until(() -> waiting() == 0);
    }

    @Test
    void whatIsRolledBackIsNotSent() {
        transactions.executeWithoutResult(status -> {
            mails.send(recipient, "Never", "text", Duration.ofDays(1));
            status.setRollbackOnly();
        });
        send(recipient, "Later", "text");

        assertThat(SERVER.await(recipient, 1).subject()).isEqualTo("Later");
    }

    @Test
    void theTextIsNotReadableInTheDatabase() {
        SERVER.refuse("MAIL", "451 try again later");

        send(recipient, "Link", "the secret link");

        byte[] stored = jdbc.sql("select body from mail").query(byte[].class).single();
        assertThat(new String(stored, StandardCharsets.ISO_8859_1)).doesNotContain("secret");
    }

    @Test
    void whenTheServerHasAProblemTheSameEmailIsSentLater() {
        SERVER.refuse("MAIL", "451 try again later");
        send(recipient, "Patience", "text");
        await().until(() -> jdbc.sql("select count(*) from mail where attempts = 1 and next_attempt_at between now() + interval '50 seconds' and now() + interval '61 seconds'")
                .query(Integer.class).single() == 1);
        String id = jdbc.sql("select id::text from mail").query(String.class).single();

        SERVER.behave();
        jdbc.sql("update mail set next_attempt_at = now()").update();

        assertThat(SERVER.await(recipient, 1).header("Message-ID")).isEqualTo("<" + id + "@signalferry.test>");
        await().until(() -> waiting() == 0);
    }

    @Test
    void anUnknownMailboxIsNotTriedAgainAndDoesNotStopTheOthers() {
        SERVER.refuse("RCPT TO:<nobody-", "550 no such user");
        send("nobody-" + recipient, "Lost", "text");
        send(recipient, "Found", "text");
        send("one@example.com,two@example.com", "No address", "text");

        assertThat(SERVER.await(recipient, 1).subject()).isEqualTo("Found");
        await().until(() -> waiting() == 0);
        assertThat(SERVER.mailsTo("two@example.com")).isEmpty();
    }

    @Test
    void anEmailThatNobodyNeedsAnyMoreIsDropped() {
        SERVER.refuse("MAIL", "451 try again later");
        send(recipient, "Too late", "text");
        await().until(() -> jdbc.sql("select attempts from mail").query(Integer.class).single() == 1);

        SERVER.behave();
        jdbc.sql("update mail set next_attempt_at = now(), expires_at = now()").update();

        await().until(() -> waiting() == 0);
        assertThat(SERVER.mailsTo(recipient)).isEmpty();
    }

    @Test
    void namesOfStrangersCannotAddHeadersOrParagraphs() {
        send(recipient, "Hello\r\nBcc: victim@example.com\n\nBuy this", "text");

        MailServer.Mail mail = SERVER.await(recipient, 1);
        assertThat(mail.subject()).isEqualTo("Hello Bcc: victim@example.com Buy this");
        assertThat(mail.header("Bcc")).isNull();
        assertThat(Mails.oneLine(" a\u2028b\t\u0000c ", 10)).isEqualTo("a b c");
        assertThat(Mails.oneLine("x".repeat(20), 10)).hasSize(10).endsWith("…");
    }

    /** Somebody in between could hide the offer of the server to encrypt. */
    @Test
    void withoutEncryptionNothingIsSent() throws Exception {
        SignalFerryProperties defaults = TestProperties.create(false, false, TestProperties.MASTER_KEY);
        SmtpClient client = new SmtpClient(new SignalFerryProperties(defaults.adminToken(), defaults.masterKey(),
                defaults.otherMasterKeys(), defaults.maxRequestSize(), defaults.targets(), defaults.http(),
                defaults.dispatcher(), defaults.retry(), defaults.circuit(), defaults.limits(), defaults.plans(),
                defaults.plansContact(), defaults.cleanUp(),
                new SignalFerryProperties.Mail("localhost", SERVER.port(), "user", "not-a-real-password", Security.STARTTLS,
                        "hooks@signalferry.test", Duration.ofSeconds(2)), defaults.warnings(), defaults.notices()));
        int before = SERVER.commands().size();

        assertThatThrownBy(() -> client.send(UUID.randomUUID(), recipient, "Hello", "text"))
                .isInstanceOf(MessagingException.class).hasMessageContaining("STARTTLS");

        assertThat(SERVER.commands().subList(before, SERVER.commands().size()))
                .noneMatch(command -> command.startsWith("AUTH") || command.startsWith("MAIL"));
    }

    @Test
    void theDelayGrowsUpToOneHour() {
        assertThat(MailSender.delay(1)).isEqualTo(Duration.ofMinutes(1));
        assertThat(MailSender.delay(4)).isEqualTo(Duration.ofMinutes(8));
        assertThat(MailSender.delay(1000)).isEqualTo(Duration.ofHours(1));
    }

    private int waiting() {
        return jdbc.sql("select count(*) from mail").query(Integer.class).single();
    }
}
