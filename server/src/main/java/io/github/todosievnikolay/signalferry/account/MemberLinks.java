package io.github.todosievnikolay.signalferry.account;

import io.github.todosievnikolay.signalferry.config.Hashing;
import io.github.todosievnikolay.signalferry.config.Tokens;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/** Links that let one member do one thing without signing in. */
@Component
class MemberLinks {

    enum Purpose {
        RESET_PASSWORD("/reset-password/"), CONFIRM_EMAIL("/confirm-email/");

        private final String path;

        Purpose(String path) {
            this.path = path;
        }
    }

    private final JdbcClient jdbc;
    private final DashboardProperties properties;

    MemberLinks(JdbcClient jdbc, DashboardProperties properties) {
        this.jdbc = jdbc;
        this.properties = properties;
    }

    record Link(String url, Instant expiresAt) {
    }

    /** @param emailed whether using this link shows that the address belongs to the member */
    record Used(UUID memberId, boolean emailed) {
    }

    /** @param emailed whether the link goes to the address of the member and to nobody else */
    Link create(UUID memberId, Purpose purpose, Duration validFor, boolean emailed) {
        String token = Tokens.next();
        Instant expiresAt = jdbc.sql("""
                        insert into member_link (token_hash, member_id, purpose, emailed, expires_at)
                        values (:hash, :memberId, :purpose, :emailed, now() + :validMs * interval '1 millisecond')
                        returning expires_at""")
                .param("hash", Hashing.sha256(token)).param("memberId", memberId).param("purpose", purpose.name())
                .param("emailed", emailed).param("validMs", validFor.toMillis())
                .query(OffsetDateTime.class).single().toInstant();
        return new Link(properties.link(purpose.path + token), expiresAt);
    }

    /** The address of the member, without using up the link: mail scanners open every link before a person does. */
    Optional<String> open(String token, Purpose purpose) {
        return jdbc.sql("""
                        select m.email from member_link l join member m on m.id = l.member_id
                        where l.token_hash = :hash and l.purpose = :purpose and l.expires_at > now()""")
                .param("hash", Hashing.sha256(token)).param("purpose", purpose.name())
                .query(String.class).optional();
    }

    /** Deleting the row makes the link work once, even if it is used twice at the same moment. */
    Optional<Used> use(String token, Purpose purpose) {
        return jdbc.sql("""
                        delete from member_link where token_hash = :hash and purpose = :purpose and expires_at > now()
                        returning member_id, emailed""")
                .param("hash", Hashing.sha256(token)).param("purpose", purpose.name())
                .query((rs, row) -> new Used(rs.getObject("member_id", UUID.class), rs.getBoolean("emailed")))
                .optional();
    }

    void deleteAll(UUID memberId, Purpose purpose) {
        jdbc.sql("delete from member_link where member_id = :id and purpose = :purpose")
                .param("id", memberId).param("purpose", purpose.name()).update();
    }

    @Scheduled(fixedDelayString = "1h")
    void cleanUp() {
        jdbc.sql("delete from member_link where expires_at <= now()").update();
    }
}
