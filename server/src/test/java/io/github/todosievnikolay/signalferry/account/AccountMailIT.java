package io.github.todosievnikolay.signalferry.account;

import static io.github.todosievnikolay.signalferry.support.Browser.PASSWORD;
import static org.assertj.core.api.Assertions.assertThat;
import static org.awaitility.Awaitility.await;

import io.github.todosievnikolay.signalferry.support.Browser;
import io.github.todosievnikolay.signalferry.support.Browser.Page;
import io.github.todosievnikolay.signalferry.support.MailServer;
import io.github.todosievnikolay.signalferry.support.MailTest;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.simple.JdbcClient;

/** Accounts on a server that can send email. */
@MailTest
class AccountMailIT {

    private static final MailServer SERVER = MailTest.SERVER;
    private static final String NEXT = "another long password";

    @LocalServerPort
    private int port;
    @Autowired
    private AccountService accounts;
    @Autowired
    private EmailConfirmations confirmations;
    @Autowired
    private SecondFactors secondFactors;
    @Autowired
    private Throttle throttle;
    @Autowired
    private JdbcClient jdbc;
    private String email;

    @BeforeEach
    void chooseAddress() {
        jdbc.sql("delete from throttle").update();
        email = UUID.randomUUID() + "@example.com";
    }

    /** With a confirmed address. The email that asked for it is the first one in the mailbox. */
    private Member member() {
        Member member = accounts.signUp("Acme", email, PASSWORD);
        SERVER.await(email, 1);
        confirmations.markConfirmed(member.id());
        return member;
    }

    private Browser signedIn() {
        return new Browser(port).signIn(email, PASSWORD);
    }

    private Page forgot(String address) {
        return new Browser(port).submit("/forgot-password", "/forgot-password", "email", address);
    }

    @Test
    void aNewAccountHasToConfirmItsAddressBeforeItInvitesOthers() {
        Browser browser = new Browser(port);
        browser.submit("/signup", "/signup", "company", "Acme", "email", email, "password", PASSWORD);
        assertThat(browser.get("/app").text()).contains("is not confirmed yet");
        assertThat(browser.submit("/app/team", "/app/team/invitations", "role", "EDITOR", "email", "new-" + email).text())
                .contains("Confirm your own email address first");
        String link = SERVER.await(email, 1).link();

        // a mail scanner opens the link, but only a person presses the button
        assertThat(new Browser(port).get(link).text()).contains("Is this your address?", email);
        assertThat(browser.get("/app").text()).contains("is not confirmed yet");
        assertThat(new Browser(port).submit(link, link).location()).isEqualTo("/login?confirmed");

        assertThat(browser.get("/app").text()).doesNotContain("is not confirmed yet");
        assertThat(new Browser(port).get("/login?confirmed").text()).contains("your email address is confirmed");
        assertThat(new Browser(port).get(link).status()).isEqualTo(404);
    }

    @Test
    void theLinkForConfirmingCanBeSentAgainButNotEndlessly() {
        accounts.signUp("Acme", email, PASSWORD);
        Browser browser = signedIn();

        for (int i = 2; i <= Throttle.MAILS_PER_MAILBOX; i++) {
            browser.submit("/app", "/app/account/confirmation");
            assertThat(browser.get("/app/account").text()).contains("Sent. Open the link in the email");
        }
        browser.submit("/app", "/app/account/confirmation");
        assertThat(browser.get("/app/account").text()).contains("There were several emails to this address already");

        String last = SERVER.await(email, Throttle.MAILS_PER_MAILBOX).link();
        String first = SERVER.mailsTo(email).getFirst().link();
        assertThat(new Browser(port).submit(last, last).location()).isEqualTo("/login?confirmed");
        assertThat(new Browser(port).get(first).status()).isEqualTo(404);
        assertThat(SERVER.mailsTo(email)).hasSize(Throttle.MAILS_PER_MAILBOX);
    }

    @Test
    void aForgottenPasswordIsReplacedAndEverySessionEnds() {
        member();
        Browser elsewhere = signedIn();
        for (int i = 0; i < Throttle.TRIES_PER_ACCOUNT; i++) {
            throttle.allowSignIn(email, "127.0.0.1");
        }
        assertThat(forgot(" " + email.toUpperCase() + " ").location()).isEqualTo("/forgot-password?sent");
        String older = SERVER.await(email, 2).link();
        forgot(email);
        String link = SERVER.await(email, 3).link();
        assertThat(link).startsWith("/reset-password/").isNotEqualTo(older);

        Browser browser = new Browser(port);
        assertThat(browser.get(link).text()).contains("Set a new password", email);
        assertThat(browser.submit(link, link, "password", "short").text()).contains("Use at least 12 characters.");
        assertThat(elsewhere.get("/app").status()).isEqualTo(200);
        assertThat(browser.submit(link, link, "password", NEXT).location()).isEqualTo("/login?reset");

        assertThat(browser.get("/login?reset").text()).contains("Your password is changed.");
        assertThat(elsewhere.get("/app").asksToSignIn()).isTrue();
        // too many wrong tries before that do not count any more
        assertThat(browser.signIn(email, NEXT).get("/app").status()).isEqualTo(200);
        assertThat(new Browser(port).submit("/login", "/login", "email", email, "password", PASSWORD).location())
                .isEqualTo("/login?wrong");
        assertThat(new Browser(port).get(link).location()).isEqualTo("/forgot-password?ended");
        assertThat(new Browser(port).get(older).location()).isEqualTo("/forgot-password?ended");
        assertThat(SERVER.await(email, 4).subject()).isEqualTo("Your password was changed");
    }

    @Test
    void theMemberHearsAboutEveryChangeOfTheSecondFactor() {
        Member member = member();
        String key = secondFactors.start(member, PASSWORD).key().replace(" ", "");
        byte[] secret = SecondFactorIT.fromBase32(key);
        long step = Totp.step(Instant.now());

        List<String> codes = secondFactors.confirm(member, Totp.code(secret, step), "").orElseThrow();
        assertThat(SERVER.await(email, 2).subject()).isEqualTo("Second factor turned on");
        secondFactors.check(member.id(), codes.getFirst());
        MailServer.Mail used = SERVER.await(email, 3);
        assertThat(used.subject()).isEqualTo("A recovery code was used");
        assertThat(used.text()).contains("Codes that are left: 9.", "Set a new password: http").doesNotContain(codes.getFirst(), key);

        jdbc.sql("update throttle set tries = :tries where key = :key").param("tries", Throttle.CODES_PER_MEMBER - 2)
                .param("key", codeCounter(member)).update();
        for (int i = 0; i < 4; i++) {
            secondFactors.check(member.id(), "123456");
        }
        assertThat(SERVER.await(email, 4).subject()).isEqualTo("Too many wrong codes");

        assertThat(secondFactors.turnOff(member, codes.getLast())).isEqualTo(SecondFactors.Check.RIGHT);
        SERVER.await(email, 6);
        assertThat(SERVER.mailsTo(email)).extracting(MailServer.Mail::subject).containsExactlyInAnyOrder("Confirm your email address",
                "Second factor turned on", "A recovery code was used", "Too many wrong codes", "A recovery code was used",
                "Second factor turned off");
    }

    /** One wrong code creates the counter of this member. */
    private byte[] codeCounter(Member member) {
        jdbc.sql("delete from throttle").update();
        secondFactors.check(member.id(), "12345 6");
        return jdbc.sql("select key from throttle").query(byte[].class).single();
    }

    @Test
    void nobodyCanFindOutWhoHasAnAccount() {
        member();

        Page unknown = forgot("unknown-" + email);
        Page known = forgot(email);

        assertThat(unknown.status()).isEqualTo(known.status());
        assertThat(unknown.location()).isEqualTo(known.location());
        assertThat(new Browser(port).get("/forgot-password?sent").text()).contains("If there is an account");
        SERVER.await(email, 2);
        assertThat(SERVER.mailsTo("unknown-" + email)).isEmpty();
    }

    @Test
    void aLinkForANewPasswordEndsAfterOneHour() {
        member();
        forgot(email);
        String link = SERVER.await(email, 2).link();
        assertThat(jdbc.sql("select max(expires_at) between now() + interval '59 minutes' and now() + interval '1 hour' from member_link where purpose = 'RESET_PASSWORD'")
                .query(Boolean.class).single()).isTrue();
        Browser browser = new Browser(port);
        browser.get(link);

        jdbc.sql("update member_link set expires_at = now()").update();

        assertThat(browser.get(link).location()).isEqualTo("/forgot-password?ended");
        assertThat(browser.submit("/forgot-password", link, "password", NEXT).location()).isEqualTo("/forgot-password?ended");
        assertThat(signedIn().get("/app").status()).isEqualTo(200);
    }

    /** Otherwise the button for confirming would also open the account. */
    @Test
    void aLinkIsGoodForOnePurposeOnly() {
        accounts.signUp("Acme", email, PASSWORD);
        String token = SERVER.await(email, 1).link().replace("/confirm-email/", "");

        assertThat(new Browser(port).get("/reset-password/" + token).location()).isEqualTo("/forgot-password?ended");
        assertThat(new Browser(port).submit("/forgot-password", "/reset-password/" + token, "password", NEXT).location())
                .isEqualTo("/forgot-password?ended");
        assertThat(new Browser(port).get("/confirm-email/" + token).status()).isEqualTo(200);
    }

    @Test
    void nobodyCanFloodAMailbox() {
        member();
        jdbc.sql("delete from throttle").update();

        for (int i = 0; i < Throttle.FORGOTTEN_PER_ADDRESS; i++) {
            assertThat(forgot(email).location()).isEqualTo("/forgot-password?sent");
        }

        assertThat(forgot(email).location()).isEqualTo("/forgot-password?throttled");
        assertThat(new Browser(port).get("/forgot-password?throttled").text()).contains("Too many requests");
        SERVER.await(email, 1 + Throttle.MAILS_PER_MAILBOX);
        await().until(() -> jdbc.sql("select tries from throttle order by tries desc limit 1").query(Integer.class).single() > 10
                && jdbc.sql("select count(*) from mail").query(Integer.class).single() == 0);
        assertThat(SERVER.mailsTo(email)).hasSize(1 + Throttle.MAILS_PER_MAILBOX);
    }

    @Test
    void aChangedPasswordIsReportedAndEndsOpenLinks() {
        member();
        forgot(email);
        String link = SERVER.await(email, 2).link();

        signedIn().submit("/app/account", "/app/account/password", "current", PASSWORD, "next", NEXT);

        assertThat(SERVER.await(email, 3).text()).contains("has just been changed", "http://localhost:8086/forgot-password");
        assertThat(new Browser(port).get(link).location()).isEqualTo("/forgot-password?ended");
    }

    @Test
    void anInvitationReachesOnlyTheInvitedPersonAndConfirmsTheAddress() {
        jdbc.sql("update tenant set name = :name where id = :id").param("name", "Acme\n\nVisit evil.example")
                .param("id", member().tenantId()).update();
        String colleague = "colleague-" + email;
        Browser browser = signedIn();

        assertThat(browser.get("/app/team").text()).contains("Send an invitation");
        assertThat(browser.submit("/app/team", "/app/team/invitations", "role", "EDITOR", "email", colleague).location()).isEqualTo("/app/team");
        assertThat(browser.get("/app/team").text()).contains("Invitation sent to " + colleague, "Open invitation")
                .doesNotContain("/join/");

        MailServer.Mail mail = SERVER.await(colleague, 1);
        assertThat(mail.text()).contains(email + " invites you to the team \"Acme Visit evil.example\"");
        Browser invited = new Browser(port);
        assertThat(invited.submit(mail.link(), mail.link(), "password", PASSWORD).location()).isEqualTo("/app");
        assertThat(invited.get("/app").text()).doesNotContain("is not confirmed yet");
    }

    @Test
    void aTeamCannotSendInvitationsEndlessly() {
        Member member = member();
        for (int i = 0; i < Throttle.INVITATIONS_PER_TENANT; i++) {
            throttle.allowInvitation(member.tenantId());
        }

        Page refused = signedIn().submit("/app/team", "/app/team/invitations", "role", "EDITOR", "email", "colleague-" + email);

        assertThat(refused.status()).isEqualTo(422);
        assertThat(refused.text()).contains("which is the limit", "value=\"colleague-" + email).doesNotContain("Open invitation");
    }

    @Test
    void warningsCanBeSwitchedOff() {
        Member member = member();
        Browser browser = signedIn();
        assertThat(browser.get("/app/account").text()).contains("checked=\"checked\"");
        assertThat(accounts.warningRecipients(member.tenantId())).containsExactly(email);

        browser.submit("/app/account", "/app/account/warnings");

        assertThat(browser.get("/app/account").text()).contains("You get no more emails about endpoints.")
                .doesNotContain("checked=\"checked\"");
        assertThat(accounts.warningRecipients(member.tenantId())).isEmpty();
        browser.submit("/app/account", "/app/account/warnings", "wanted", "true");
        assertThat(accounts.warningRecipients(member.tenantId())).containsExactly(email);
    }
}
