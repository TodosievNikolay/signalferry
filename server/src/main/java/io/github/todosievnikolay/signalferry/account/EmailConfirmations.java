package io.github.todosievnikolay.signalferry.account;

import io.github.todosievnikolay.signalferry.account.MemberLinks.Purpose;
import io.github.todosievnikolay.signalferry.mail.Mails;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import java.time.Duration;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Whether an address belongs to the person who typed it. Until that is clear, SignalFerry sends nothing there by itself
 * and invites nobody in the name of this person: it would be a tool for bothering strangers.
 */
@Service
public class EmailConfirmations {

    private static final Duration VALID_FOR = Duration.ofDays(3);

    private final JdbcClient jdbc;
    private final MemberLinks links;
    private final Mails mails;
    private final Throttle throttle;

    EmailConfirmations(JdbcClient jdbc, MemberLinks links, Mails mails, Throttle throttle) {
        this.jdbc = jdbc;
        this.links = links;
        this.mails = mails;
        this.throttle = throttle;
    }

    boolean isConfirmed(UUID memberId) {
        return jdbc.sql("select email_confirmed_at is not null from member where id = :id")
                .param("id", memberId).query(Boolean.class).optional().orElse(false);
    }

    /** Never without a mail server, because then nobody could change it. */
    public boolean isMissing(Member member) {
        return mails.enabled() && !isConfirmed(member.id());
    }

    /** @return false if there were too many emails to this address already */
    @Transactional
    public boolean request(Member member) {
        if (!isMissing(member)) {
            return true;
        }
        if (!throttle.allowMail(member.email())) {
            return false;
        }
        mails.send(member.email(), "Confirm your email address", """
                Hello,

                somebody has created a SignalFerry account with this email address. If that was you, open this link to \
                confirm it:

                %s

                The link works once, for three days. If it was not you, there is nothing to do.
                """.formatted(links.create(member.id(), Purpose.CONFIRM_EMAIL, VALID_FOR, true).url()), VALID_FOR);
        return true;
    }

    String open(String token) {
        return links.open(token, Purpose.CONFIRM_EMAIL).orElseThrow(() -> new NotFoundException("link"));
    }

    @Transactional
    void confirm(String token) {
        UUID memberId = links.use(token, Purpose.CONFIRM_EMAIL).orElseThrow(() -> new NotFoundException("link")).memberId();
        markConfirmed(memberId);
        links.deleteAll(memberId, Purpose.CONFIRM_EMAIL);
    }

    void markConfirmed(UUID memberId) {
        jdbc.sql("update member set email_confirmed_at = now() where id = :id and email_confirmed_at is null")
                .param("id", memberId).update();
    }
}
