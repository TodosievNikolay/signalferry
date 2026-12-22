package io.github.todosievnikolay.signalferry.account;

import io.github.todosievnikolay.signalferry.config.Hashing;
import io.github.todosievnikolay.signalferry.config.Ids;
import io.github.todosievnikolay.signalferry.web.ConflictException;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Base64;
import java.util.List;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Links that let one person join a tenant. SignalFerry sends no email yet, so the inviting person passes them on. */
@Service
public class InvitationService {

    private static final Duration VALID_FOR = Duration.ofDays(7);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final JdbcClient jdbc;
    private final AccountService accounts;
    private final DashboardProperties properties;

    InvitationService(JdbcClient jdbc, AccountService accounts, DashboardProperties properties) {
        this.jdbc = jdbc;
        this.accounts = accounts;
        this.properties = properties;
    }

    /** @param url shown only once: whoever has it can join */
    public record NewInvitation(UUID id, String email, String url, Instant expiresAt) {
    }

    public record Listed(UUID id, String email, Instant expiresAt) {
    }

    public record Open(String company, String email) {
    }

    @Transactional
    public NewInvitation invite(UUID tenantId, String email) {
        String address = Emails.normalise(email);
        if (accounts.exists(address)) {
            throw new ConflictException("There is already an account with this email address.");
        }
        byte[] random = new byte[32];
        RANDOM.nextBytes(random);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(random);
        UUID id = Ids.next();
        Instant expiresAt = jdbc.sql("""
                        insert into invitation (id, tenant_id, email, token_hash, expires_at)
                        values (:id, :tenantId, :email, :hash, now() + :validMs * interval '1 millisecond')
                        returning expires_at""")
                .param("id", id).param("tenantId", tenantId).param("email", address)
                .param("hash", Hashing.sha256(token)).param("validMs", VALID_FOR.toMillis())
                .query(OffsetDateTime.class).single().toInstant();
        return new NewInvitation(id, address, properties.link("/join/" + token), expiresAt);
    }

    public List<Listed> list(UUID tenantId) {
        return jdbc.sql("""
                        select id, email, expires_at from invitation
                        where tenant_id = :tenantId and expires_at > now() order by id desc""")
                .param("tenantId", tenantId)
                .query((rs, row) -> new Listed(rs.getObject("id", UUID.class), rs.getString("email"),
                        rs.getObject("expires_at", OffsetDateTime.class).toInstant()))
                .list();
    }

    @Transactional
    public void withdraw(UUID tenantId, UUID id) {
        int deleted = jdbc.sql("delete from invitation where id = :id and tenant_id = :tenantId")
                .param("id", id).param("tenantId", tenantId).update();
        if (deleted == 0) {
            throw new NotFoundException("invitation");
        }
    }

    Open open(String token) {
        return jdbc.sql("""
                        select t.name, i.email from invitation i join tenant t on t.id = i.tenant_id
                        where i.token_hash = :hash and i.expires_at > now()""")
                .param("hash", Hashing.sha256(token))
                .query((rs, row) -> new Open(rs.getString("name"), rs.getString("email")))
                .optional().orElseThrow(() -> new NotFoundException("invitation"));
    }

    /** Deleting the row first makes the link work once, even if it is used twice at the same moment. */
    @Transactional
    Member accept(String token, String password) {
        record Used(UUID tenantId, String email) {
        }
        Used used = jdbc.sql("""
                        delete from invitation where token_hash = :hash and expires_at > now()
                        returning tenant_id, email""")
                .param("hash", Hashing.sha256(token))
                .query((rs, row) -> new Used(rs.getObject("tenant_id", UUID.class), rs.getString("email")))
                .optional().orElseThrow(() -> new NotFoundException("invitation"));
        return accounts.add(used.tenantId(), used.email(), password);
    }

    @Scheduled(fixedDelayString = "1h")
    void cleanUp() {
        jdbc.sql("delete from invitation where expires_at <= now()").update();
    }
}
