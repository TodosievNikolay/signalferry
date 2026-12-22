package io.github.todosievnikolay.signalferry.account;

import io.github.todosievnikolay.signalferry.config.Ids;
import io.github.todosievnikolay.signalferry.tenant.TenantService;
import io.github.todosievnikolay.signalferry.web.ConflictException;
import io.github.todosievnikolay.signalferry.web.InvalidRequestException;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** People who use the dashboard. */
@Service
public class AccountService {

    private final JdbcClient jdbc;
    private final TenantService tenants;
    private final Passwords passwords;
    private final Sessions sessions;

    AccountService(JdbcClient jdbc, TenantService tenants, Passwords passwords, Sessions sessions) {
        this.jdbc = jdbc;
        this.tenants = tenants;
        this.passwords = passwords;
        this.sessions = sessions;
    }

    public record Listed(UUID id, String email, Instant createdAt) {
    }

    record Credentials(Member member, String passwordHash) {
    }

    /** Creates a tenant and its first member. */
    @Transactional
    public Member signUp(String company, String email, String password) {
        return add(tenants.create(company), email, password);
    }

    @Transactional
    Member add(UUID tenantId, String email, String password) {
        Passwords.problem(password).ifPresent(problem -> {
            throw new InvalidRequestException(problem);
        });
        Member member = new Member(Ids.next(), tenantId, Emails.normalise(email));
        int inserted = jdbc.sql("""
                        insert into member (id, tenant_id, email, password_hash)
                        values (:id, :tenantId, :email, :hash) on conflict (email) do nothing""")
                .param("id", member.id()).param("tenantId", tenantId).param("email", member.email())
                .param("hash", passwords.hash(password)).update();
        if (inserted == 0) {
            throw new ConflictException("There is already an account with this email address.");
        }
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

    /** Empty if somebody has removed this member since the session began. */
    public Optional<String> companyOf(Member member) {
        return jdbc.sql("select t.name from member m join tenant t on t.id = m.tenant_id where m.id = :id")
                .param("id", member.id()).query(String.class).optional();
    }

    public List<Listed> list(UUID tenantId) {
        return jdbc.sql("select id, email, created_at from member where tenant_id = :tenantId order by id")
                .param("tenantId", tenantId)
                .query((rs, row) -> new Listed(rs.getObject("id", UUID.class), rs.getString("email"),
                        rs.getObject("created_at", OffsetDateTime.class).toInstant()))
                .list();
    }

    /** @param sessionId the session that stays; all others of this member end, in case somebody else has one */
    @Transactional
    public void changePassword(Member member, String current, String next, String sessionId) {
        Credentials credentials = credentials(member.email()).orElseThrow(() -> new NotFoundException("account"));
        if (!passwords.matches(current, credentials.passwordHash())) {
            throw new InvalidRequestException("The current password is wrong.");
        }
        Passwords.problem(next).ifPresent(problem -> {
            throw new InvalidRequestException(problem);
        });
        jdbc.sql("update member set password_hash = :hash where id = :id")
                .param("hash", passwords.hash(next)).param("id", member.id()).update();
        sessions.endAllExcept(member.id(), sessionId);
    }

    @Transactional
    public void remove(Member caller, UUID memberId) {
        if (caller.id().equals(memberId)) {
            throw new ConflictException("You cannot remove yourself. Ask a colleague to do it.");
        }
        // Two members removing each other at the same time would leave a tenant that nobody can open. The lock puts
        // them in order, and the second one finds that the caller is gone.
        jdbc.sql("select id from tenant where id = :id for update").param("id", caller.tenantId())
                .query(UUID.class).single();
        int deleted = jdbc.sql("""
                        delete from member where id = :id and tenant_id = :tenantId
                          and exists (select 1 from member where id = :caller)""")
                .param("id", memberId).param("tenantId", caller.tenantId()).param("caller", caller.id()).update();
        if (deleted == 0) {
            throw new NotFoundException("member");
        }
        sessions.endAll(memberId);
    }
}
