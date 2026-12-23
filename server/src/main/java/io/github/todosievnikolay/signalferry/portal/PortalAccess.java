package io.github.todosievnikolay.signalferry.portal;

import io.github.todosievnikolay.signalferry.account.DashboardProperties;
import io.github.todosievnikolay.signalferry.config.Hashing;
import io.github.todosievnikolay.signalferry.config.Tokens;
import io.github.todosievnikolay.signalferry.consumer.ConsumerService;
import io.github.todosievnikolay.signalferry.web.InvalidRequestException;
import java.net.URI;
import java.net.URISyntaxException;
import java.time.Duration;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Links into the portal and the sessions that begin with them.
 *
 * <p>A link works until it ends and not only once. Programs that show a preview or look for viruses open it before the
 * customer does, and they would use it up.
 */
@Service
public class PortalAccess {

    static final String OPEN_PATH = "/portal/open/";

    private final JdbcClient jdbc;
    private final ConsumerService consumers;
    private final DashboardProperties dashboard;
    private final PortalProperties properties;

    PortalAccess(JdbcClient jdbc, ConsumerService consumers, DashboardProperties dashboard, PortalProperties properties) {
        this.jdbc = jdbc;
        this.consumers = consumers;
        this.dashboard = dashboard;
        this.properties = properties;
    }

    /** @param url a secret: whoever has it can change the endpoints of the consumer */
    public record Link(String url, Instant expiresAt) {
    }

    public Link createLink(UUID tenantId, String consumerKey, @Nullable String returnUrl, Duration validFor) {
        if (returnUrl != null) {
            checkReturnUrl(returnUrl);
        }
        String token = Tokens.next();
        Instant expiresAt = jdbc.sql("""
                        insert into portal_access (token_hash, kind, consumer_id, return_url, expires_at)
                        values (:hash, 'LINK', :consumerId, :returnUrl, now() + :validMs * interval '1 millisecond')
                        returning expires_at""")
                .param("hash", Hashing.sha256(token)).param("consumerId", consumers.get(tenantId, consumerKey).id())
                .param("returnUrl", returnUrl).param("validMs", validFor.toMillis())
                .query(OffsetDateTime.class).single().toInstant();
        return new Link(dashboard.link(OPEN_PATH + token), expiresAt);
    }

    /** It becomes a link on a page, and "javascript:" would run there with the rights of the customer. */
    private static void checkReturnUrl(String url) {
        try {
            URI uri = new URI(url);
            if (uri.getHost() != null && ("https".equalsIgnoreCase(uri.getScheme()) || "http".equalsIgnoreCase(uri.getScheme()))) {
                return;
            }
        } catch (URISyntaxException e) {
            // the same answer as for other wrong URLs
        }
        throw new InvalidRequestException("returnUrl must be a complete URL that starts with https:// or http://");
    }

    /**
     * Begins a session.
     *
     * @return the value of the cookie, or nothing if the link has ended
     */
    @Transactional
    Optional<String> enter(String linkToken) {
        byte[] link = Hashing.sha256(linkToken);
        // Waits for endAll. Without this, a session could begin while all others are being ended, and stay.
        jdbc.sql("""
                        select c.id from portal_access a join consumer c on c.id = a.consumer_id
                        where a.token_hash = :link for key share of c""").param("link", link).query(UUID.class).optional();
        String token = Tokens.next();
        int inserted = jdbc.sql("""
                        insert into portal_access (token_hash, kind, consumer_id, return_url, expires_at)
                        select :hash, 'SESSION', consumer_id, return_url, now() + :validMs * interval '1 millisecond'
                        from portal_access where token_hash = :link and kind = 'LINK' and expires_at > now()""")
                .param("hash", Hashing.sha256(token)).param("link", link)
                .param("validMs", properties.session().toMillis()).update();
        return inserted == 0 ? Optional.empty() : Optional.of(token);
    }

    /** Asked for every request, so it counts at once when the tenant ends the access or deletes the consumer. */
    Optional<PortalUser> user(String sessionToken) {
        return jdbc.sql("""
                        select c.tenant_id, c.id, c.key, c.name, t.name as company, a.return_url
                        from portal_access a
                        join consumer c on c.id = a.consumer_id
                        join tenant t on t.id = c.tenant_id
                        where a.token_hash = :hash and a.kind = 'SESSION' and a.expires_at > now()""")
                .param("hash", Hashing.sha256(sessionToken))
                .query((rs, row) -> new PortalUser(rs.getObject("tenant_id", UUID.class), rs.getObject("id", UUID.class),
                        rs.getString("key"), rs.getString("name"), rs.getString("company"), rs.getString("return_url")))
                .optional();
    }

    void leave(String sessionToken) {
        jdbc.sql("delete from portal_access where token_hash = :hash and kind = 'SESSION'")
                .param("hash", Hashing.sha256(sessionToken)).update();
    }

    /** Ends all links of the consumer and signs everybody out who came in through one. */
    @Transactional
    public void endAll(UUID tenantId, String consumerKey) {
        UUID consumer = consumers.get(tenantId, consumerKey).id();
        // the counterpart of the lock in enter
        jdbc.sql("select id from consumer where id = :id for update").param("id", consumer).query(UUID.class).optional();
        jdbc.sql("delete from portal_access where consumer_id = :id").param("id", consumer).update();
    }

    @Scheduled(fixedDelayString = "1h")
    void cleanUp() {
        jdbc.sql("delete from portal_access where expires_at <= now()").update();
    }
}
