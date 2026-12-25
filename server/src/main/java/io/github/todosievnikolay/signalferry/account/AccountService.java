package io.github.todosievnikolay.signalferry.account;

import io.github.todosievnikolay.signalferry.activity.Action;
import io.github.todosievnikolay.signalferry.activity.ActivityLog;
import io.github.todosievnikolay.signalferry.activity.Difference;
import io.github.todosievnikolay.signalferry.config.Ids;
import io.github.todosievnikolay.signalferry.mail.Mails;
import io.github.todosievnikolay.signalferry.tenant.TenantService;
import io.github.todosievnikolay.signalferry.web.ConflictException;
import io.github.todosievnikolay.signalferry.web.ForbiddenException;
import io.github.todosievnikolay.signalferry.web.InvalidRequestException;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/** People who use the dashboard. */
@Service
public class AccountService {

    private final JdbcClient jdbc;
    private final TenantService tenants;
    private final Passwords passwords;
    private final Sessions sessions;
    private final EmailConfirmations confirmations;
    private final MemberLinks links;
    private final Mails mails;
    private final Throttle throttle;
    private final DashboardProperties properties;
    private final ActivityLog log;
    private final TransactionTemplate transaction;

    AccountService(JdbcClient jdbc, TenantService tenants, Passwords passwords, Sessions sessions,
            EmailConfirmations confirmations, MemberLinks links, Mails mails, Throttle throttle,
            DashboardProperties properties, TransactionTemplate transaction, ActivityLog log) {
        this.jdbc = jdbc;
        this.tenants = tenants;
        this.passwords = passwords;
        this.sessions = sessions;
        this.confirmations = confirmations;
        this.links = links;
        this.mails = mails;
        this.throttle = throttle;
        this.properties = properties;
        this.transaction = transaction;
        this.log = log;
    }

    public record Listed(UUID id, String email, Role role, boolean secondFactor, Instant createdAt) {
    }

    /** @param secondFactorRequired whether an owner demands one from the whole team */
    public record Access(String company, Role role, boolean secondFactorRequired, boolean secondFactor) {

        public boolean owesSecondFactor() {
            return secondFactorRequired && !secondFactor;
        }
    }

    record Credentials(Member member, String passwordHash) {
    }

    /** Creates a tenant and its first member. */
    @Transactional
    public Member signUp(String company, String email, String password) {
        Member member = add(tenants.create(company), email, password, Role.OWNER, false);
        confirmations.request(member);
        return member;
    }

    /** @param confirmed whether it is certain that the address belongs to this person */
    @Transactional
    Member add(UUID tenantId, String email, String password, Role role, boolean confirmed) {
        Passwords.problem(password).ifPresent(problem -> {
            throw new InvalidRequestException(problem);
        });
        Member member = new Member(Ids.next(), tenantId, Emails.normalise(email));
        int inserted = jdbc.sql("""
                        insert into member (id, tenant_id, email, role, password_hash, email_confirmed_at)
                        values (:id, :tenantId, :email, :role, :hash, case when :confirmed then now() end)
                        on conflict (email) do nothing""")
                .param("id", member.id()).param("tenantId", tenantId).param("email", member.email())
                .param("role", role.name()).param("hash", passwords.hash(password)).param("confirmed", confirmed).update();
        if (inserted == 0) {
            throw new ConflictException("There is already an account with this email address.");
        }
        log.addFor(member, tenantId, Action.MEMBER_JOINED, "role: " + role.label());
        return member;
    }

    boolean exists(String email) {
        return credentials(email).isPresent();
    }

    Optional<Credentials> credentials(String email) {
        return jdbc.sql("select id, tenant_id, email, password_hash from member where email = :email")
                .param("email", Emails.normalise(email))
                .query((rs, row) -> new Credentials(new Member(rs.getObject("id", UUID.class),
                        rs.getObject("tenant_id", UUID.class), rs.getString("email")), rs.getString("password_hash")))
                .optional();
    }

    /**
     * Asked for every page and never kept in the session, so a new role counts at once. Empty if somebody has removed
     * this member since the session began.
     */
    public Optional<Access> accessOf(Member member) {
        return jdbc.sql("""
                        select t.name, m.role, t.second_factor_required, f.confirmed_at is not null as second_factor
                        from member m join tenant t on t.id = m.tenant_id left join second_factor f on f.member_id = m.id
                        where m.id = :id""")
                .param("id", member.id())
                .query((rs, row) -> new Access(rs.getString("name"), Role.valueOf(rs.getString("role")),
                        rs.getBoolean("second_factor_required"), rs.getBoolean("second_factor"))).optional();
    }

    public List<Listed> list(UUID tenantId) {
        return jdbc.sql("""
                        select m.id, m.email, m.role, f.confirmed_at is not null as second_factor, m.created_at
                        from member m left join second_factor f on f.member_id = m.id
                        where m.tenant_id = :tenantId order by m.id""")
                .param("tenantId", tenantId)
                .query((rs, row) -> new Listed(rs.getObject("id", UUID.class), rs.getString("email"),
                        Role.valueOf(rs.getString("role")), rs.getBoolean("second_factor"),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant()))
                .list();
    }

    /** @param sessionId the session that stays; all others of this member end, in case somebody else has one */
    public void changePassword(Member member, String current, String next, String sessionId) {
        requirePassword(member, current);
        Passwords.problem(next).ifPresent(problem -> {
            throw new InvalidRequestException(problem);
        });
        transaction.executeWithoutResult(status -> setPassword(member.id(), next, sessionId));
    }

    /**
     * For steps that a session alone must not be enough for. The caller has no transaction: a wrong try must stay
     * counted.
     */
    void requirePassword(Member member, String password) {
        if (!throttle.allowPasswordCheck(member.id())) {
            throw new InvalidRequestException("Too many tries. Wait 15 minutes and try again.");
        }
        Credentials credentials = credentials(member.email()).orElseThrow(() -> new NotFoundException("account"));
        if (!passwords.matches(password, credentials.passwordHash())) {
            throw new InvalidRequestException("The current password is wrong.");
        }
        throttle.passwordWasRight(member.id());
    }

    /** @param sessionId the session that stays, or an empty text */
    @Transactional
    void setPassword(UUID memberId, String password, String sessionId) {
        Member member = jdbc.sql("update member set password_hash = :hash where id = :id returning tenant_id, email")
                .param("hash", passwords.hash(password)).param("id", memberId)
                .query((rs, row) -> new Member(memberId, rs.getObject("tenant_id", UUID.class), rs.getString("email")))
                .single();
        // with a link nobody is signed in, but it can only be this person
        log.addFor(member, member.tenantId(), Action.PASSWORD_CHANGED, "");
        // whoever has an older link must not be able to undo this
        links.deleteAll(memberId, MemberLinks.Purpose.RESET_PASSWORD);
        sessions.endAllExcept(memberId, sessionId);
        tell(memberId, "Your password was changed", """
                the password of your SignalFerry account has just been changed. If that was you, there is nothing to do.

                If it was not you, somebody else has had access to your account. Set a new password at once.""");
    }

    /** News about the account itself, so that a change by somebody else does not stay unnoticed. */
    @Transactional
    void tell(UUID memberId, String subject, String text) {
        if (mails.enabled() && confirmations.isConfirmed(memberId)) {
            String email = jdbc.sql("select email from member where id = :id").param("id", memberId)
                    .query(String.class).single();
            mails.send(email, subject, """
                    Hello,

                    %s

                    Set a new password: %s
                    """.formatted(text, properties.link("/forgot-password")), Duration.ofDays(1));
        }
    }

    public boolean wantsWarnings(Member member) {
        return jdbc.sql("select wants_warnings from member where id = :id").param("id", member.id())
                .query(Boolean.class).single();
    }

    @Transactional
    public void setWantsWarnings(Member member, boolean wanted) {
        jdbc.sql("update member set wants_warnings = :wanted where id = :id")
                .param("wanted", wanted).param("id", member.id()).update();
    }

    /** The addresses for emails about endpoints. */
    public List<String> warningRecipients(UUID tenantId) {
        return jdbc.sql("""
                        select email from member
                        where tenant_id = :tenantId and wants_warnings and email_confirmed_at is not null order by id""")
                .param("tenantId", tenantId).query(String.class).list();
    }

    /** The addresses for emails about the plan. */
    public List<String> ownerAddresses(UUID tenantId) {
        return jdbc.sql("""
                        select email from member
                        where tenant_id = :tenantId and role = 'OWNER' and email_confirmed_at is not null order by id""")
                .param("tenantId", tenantId).query(String.class).list();
    }

    @Transactional
    public void changeRole(Member caller, UUID memberId, Role role) {
        lockTeam(caller, memberId, "You cannot change your own role. Ask another owner to do it.");
        record Changed(String email, Role before) {
        }
        Changed member = jdbc.sql("""
                        update member set role = :role where id = :id and tenant_id = :tenantId
                        returning new.email, old.role as before""")
                .param("role", role.name()).param("id", memberId).param("tenantId", caller.tenantId())
                .query((rs, row) -> new Changed(rs.getString("email"), Role.valueOf(rs.getString("before"))))
                .optional().orElseThrow(() -> new NotFoundException("member"));
        if (member.before() != role) {
            log.add(caller.tenantId(), Action.ROLE_CHANGED, memberId, member.email(),
                    new Difference().compare("role", member.before().label(), role.label()).toString());
        }
    }

    @Transactional
    public void remove(Member caller, UUID memberId) {
        lockTeam(caller, memberId, "You cannot remove yourself. Ask another owner to do it.");
        String email = jdbc.sql("delete from member where id = :id and tenant_id = :tenantId returning email")
                .param("id", memberId).param("tenantId", caller.tenantId())
                .query(String.class).optional().orElseThrow(() -> new NotFoundException("member"));
        log.add(caller.tenantId(), Action.MEMBER_REMOVED, memberId, email, "");
        sessions.endAll(memberId);
    }

    /**
     * Keeps at least one owner in every team: nobody changes the own membership, so the caller stays one. The lock is
     * for two owners who remove each other at the same moment: the second one is no owner any more.
     */
    private void lockTeam(Member caller, UUID memberId, String problem) {
        if (caller.id().equals(memberId)) {
            throw new ConflictException(problem);
        }
        jdbc.sql("select id from tenant where id = :id for update").param("id", caller.tenantId())
                .query(UUID.class).single();
        if (accessOf(caller).filter(access -> access.role().canManage()).isEmpty()) {
            throw new ForbiddenException("Only an owner can change the team.");
        }
    }
}
