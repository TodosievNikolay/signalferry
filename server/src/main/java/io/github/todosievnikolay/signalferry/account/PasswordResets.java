package io.github.todosievnikolay.signalferry.account;

import io.github.todosievnikolay.signalferry.account.MemberLinks.Link;
import io.github.todosievnikolay.signalferry.account.MemberLinks.Purpose;
import io.github.todosievnikolay.signalferry.activity.Action;
import io.github.todosievnikolay.signalferry.activity.ActivityLog;
import io.github.todosievnikolay.signalferry.mail.Mails;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** For people who have forgotten their password. */
@Service
class PasswordResets {

    private static final Duration VALID_FOR = Duration.ofHours(1);
    /** The operator passes the link on by hand, which takes longer. */
    private static final Duration VALID_FOR_BY_HAND = Duration.ofDays(1);

    private final AccountService accounts;
    private final EmailConfirmations confirmations;
    private final MemberLinks links;
    private final Mails mails;
    private final Throttle throttle;
    private final ActivityLog log;

    PasswordResets(AccountService accounts, EmailConfirmations confirmations, MemberLinks links, Mails mails,
            Throttle throttle, ActivityLog log) {
        this.accounts = accounts;
        this.confirmations = confirmations;
        this.links = links;
        this.mails = mails;
        this.throttle = throttle;
        this.log = log;
    }

    /** @param url whoever has it can take over the account */
    record NewLink(String email, String url, Instant expiresAt) {
    }

    /** Says nothing about whether there is such an account; only the owner of the mailbox gets to know that. */
    @Transactional
    void sendLink(String email) {
        String address = Emails.normalise(email);
        if (!mails.enabled() || !throttle.allowMail(address)) {
            return;
        }
        accounts.credentials(address).map(AccountService.Credentials::member).ifPresent(member ->
                mails.send(member.email(), "Set a new password", """
                        Hello,

                        somebody has asked for a new password for your SignalFerry account. If that was you, open this \
                        link to set one:

                        %s

                        The link works once, for one hour. If it was not you, there is nothing to do: your password \
                        stays as it is.
                        """.formatted(links.create(member.id(), Purpose.RESET_PASSWORD, VALID_FOR, true).url()), VALID_FOR));
    }

    /** For an operator without a mail server. */
    @Transactional
    NewLink createLink(String email) {
        Member member = accounts.credentials(email).map(AccountService.Credentials::member)
                .orElseThrow(() -> new NotFoundException("account"));
        Link link = links.create(member.id(), Purpose.RESET_PASSWORD, VALID_FOR_BY_HAND, false);
        log.add(member.tenantId(), Action.PASSWORD_LINK_CREATED, member.id(), member.email(), "");
        return new NewLink(member.email(), link.url(), link.expiresAt());
    }

    /** @return the address of the account, or nothing if the link has ended */
    Optional<String> open(String token) {
        return links.open(token, Purpose.RESET_PASSWORD);
    }

    /** @return false if the link has ended */
    @Transactional
    boolean reset(String token, String password) {
        MemberLinks.Used used = links.use(token, Purpose.RESET_PASSWORD).orElse(null);
        if (used == null) {
            return false;
        }
        if (used.emailed()) {
            confirmations.markConfirmed(used.memberId());
        }
        accounts.setPassword(used.memberId(), password, "");
        return true;
    }
}
