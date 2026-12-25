package io.github.todosievnikolay.signalferry.account;

import io.github.todosievnikolay.signalferry.activity.Action;
import io.github.todosievnikolay.signalferry.activity.ActivityLog;
import io.github.todosievnikolay.signalferry.config.Hashing;
import io.github.todosievnikolay.signalferry.config.Ids;
import io.github.todosievnikolay.signalferry.config.Tokens;
import io.github.todosievnikolay.signalferry.mail.Mails;
import io.github.todosievnikolay.signalferry.web.ConflictException;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Links that let one person join a tenant. Without a mail server the inviting person passes them on. */
@Service
public class InvitationService {

    private static final Duration VALID_FOR = Duration.ofDays(7);
    private static final int MAX_COMPANY = 60;

    private final JdbcClient jdbc;
    private final AccountService accounts;
    private final EmailConfirmations confirmations;
    private final Throttle throttle;
    private final Mails mails;
    private final ActivityLog log;
    private final DashboardProperties properties;

    InvitationService(JdbcClient jdbc, AccountService accounts, EmailConfirmations confirmations, Throttle throttle,
            Mails mails, DashboardProperties properties, ActivityLog log) {
        this.jdbc = jdbc;
        this.accounts = accounts;
        this.confirmations = confirmations;
        this.throttle = throttle;
        this.mails = mails;
        this.properties = properties;
        this.log = log;
    }

    /** @param url shown only once: whoever has it can join */
    public record NewInvitation(UUID id, String email, Role role, String url, Instant expiresAt) {
    }

    public record Listed(UUID id, String email, Role role, Instant expiresAt) {
    }

    /** @param secondFactorRequired whether this person has to set one up right after joining */
    public record Open(String company, String email, Role role, boolean secondFactorRequired) {
    }

    /** For somebody who passes the link on. */
    @Transactional
    public NewInvitation invite(UUID tenantId, String email, Role role) {
        return create(tenantId, email, role, false);
    }

    /** Only the invited person gets the link, so using it also confirms the address. */
    @Transactional
    public void inviteByEmail(Member caller, String email, Role role) {
        if (confirmations.isMissing(caller)) {
            throw new ConflictException("Confirm your own email address first, see your account.");
        }
        NewInvitation invitation = create(caller.tenantId(), email, role, true);
        if (!throttle.allowInvitation(caller.tenantId())) {
            throw new ConflictException("Your team has sent " + Throttle.INVITATIONS_PER_TENANT
                    + " invitations within a day, which is the limit. Try again tomorrow.");
        }
        String company = Mails.oneLine(accounts.accessOf(caller).map(AccountService.Access::company)
                .orElseThrow(() -> new NotFoundException("account")), MAX_COMPANY);
        mails.send(invitation.email(), "Invitation to SignalFerry", """
                Hello,

                %s invites you to the team "%s" on SignalFerry, which delivers webhooks. Open this link to choose a \
                password and join:

                %s

                The link works once, for seven days. If you do not know what this is about, there is nothing to do.
                """.formatted(caller.email(), company, invitation.url()), VALID_FOR);
    }

    private NewInvitation create(UUID tenantId, String email, Role role, boolean emailed) {
        String address = Emails.normalise(email);
        if (accounts.exists(address)) {
            throw new ConflictException("There is already an account with this email address.");
        }
        String token = Tokens.next();
        UUID id = Ids.next();
        Instant expiresAt = jdbc.sql("""
                        insert into invitation (id, tenant_id, email, role, token_hash, emailed, expires_at)
                        values (:id, :tenantId, :email, :role, :hash, :emailed, now() + :validMs * interval '1 millisecond')
                        returning expires_at""")
                .param("id", id).param("tenantId", tenantId).param("email", address)
                .param("role", role.name()).param("hash", Hashing.sha256(token)).param("emailed", emailed)
                .param("validMs", VALID_FOR.toMillis())
                .query(OffsetDateTime.class).single().toInstant();
        log.add(tenantId, Action.MEMBER_INVITED, id, address, "role: " + role.label());
        return new NewInvitation(id, address, role, properties.link("/join/" + token), expiresAt);
    }

    public List<Listed> list(UUID tenantId) {
        return jdbc.sql("""
                        select id, email, role, expires_at from invitation
                        where tenant_id = :tenantId and expires_at > now() order by id desc""")
                .param("tenantId", tenantId)
                .query((rs, row) -> new Listed(rs.getObject("id", UUID.class), rs.getString("email"),
                        Role.valueOf(rs.getString("role")), rs.getObject("expires_at", OffsetDateTime.class).toInstant()))
                .list();
    }

    @Transactional
    public void withdraw(UUID tenantId, UUID id) {
        String email = jdbc.sql("delete from invitation where id = :id and tenant_id = :tenantId returning email")
                .param("id", id).param("tenantId", tenantId)
                .query(String.class).optional().orElseThrow(() -> new NotFoundException("invitation"));
        log.add(tenantId, Action.INVITATION_WITHDRAWN, id, email, "");
    }

    Open open(String token) {
        return jdbc.sql("""
                        select t.name, i.email, i.role, t.second_factor_required
                        from invitation i join tenant t on t.id = i.tenant_id
                        where i.token_hash = :hash and i.expires_at > now()""")
                .param("hash", Hashing.sha256(token))
                .query((rs, row) -> new Open(rs.getString("name"), rs.getString("email"),
                        Role.valueOf(rs.getString("role")), rs.getBoolean("second_factor_required")))
                .optional().orElseThrow(() -> new NotFoundException("invitation"));
    }

    /** Deleting the row first makes the link work once, even if it is used twice at the same moment. */
    @Transactional
    Member accept(String token, String password) {
        record Used(UUID tenantId, String email, Role role, boolean emailed) {
        }
        Used used = jdbc.sql("""
                        delete from invitation where token_hash = :hash and expires_at > now()
                        returning tenant_id, email, role, emailed""")
                .param("hash", Hashing.sha256(token))
                .query((rs, row) -> new Used(rs.getObject("tenant_id", UUID.class), rs.getString("email"),
                        Role.valueOf(rs.getString("role")), rs.getBoolean("emailed")))
                .optional().orElseThrow(() -> new NotFoundException("invitation"));
        return accounts.add(used.tenantId(), used.email(), password, used.role(), used.emailed());
    }

    @Scheduled(fixedDelayString = "1h")
    void cleanUp() {
        jdbc.sql("delete from invitation where expires_at <= now()").update();
    }
}
