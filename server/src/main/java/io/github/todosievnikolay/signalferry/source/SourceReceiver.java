package io.github.todosievnikolay.signalferry.source;

import io.github.todosievnikolay.signalferry.config.Hashing;
import io.github.todosievnikolay.signalferry.encryption.Encryption;
import io.github.todosievnikolay.signalferry.message.Envelope;
import io.github.todosievnikolay.signalferry.message.EventTypes;
import io.github.todosievnikolay.signalferry.message.MessageService;
import io.github.todosievnikolay.signalferry.tenant.LimitService;
import io.github.todosievnikolay.signalferry.web.ContentTooLargeException;
import io.github.todosievnikolay.signalferry.web.MonthlyLimitException;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import io.github.todosievnikolay.signalferry.web.TooManyRequestsException;
import java.nio.charset.StandardCharsets;
import java.time.Clock;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * Turns the request of a sender into a message of the consumer. Anybody can call this, so nothing is believed, parsed or
 * counted before the signature is right. What is wrong is noted at the source: the sender is a program, and the person who
 * can repair it looks at the dashboard.
 */
@Service
class SourceReceiver {

    private static final String UNKNOWN_EVENT = "event";

    private final JdbcClient jdbc;
    private final Encryption encryption;
    private final MessageService messages;
    private final LimitService limits;
    private final JsonMapper json;
    private final Clock clock = Clock.systemUTC();

    SourceReceiver(JdbcClient jdbc, Encryption encryption, MessageService messages, LimitService limits, JsonMapper json) {
        this.jdbc = jdbc;
        this.encryption = encryption;
        this.messages = messages;
        this.limits = limits;
        this.json = json;
    }

    /** @param noted whether the source already shows that it works */
    record Target(UUID id, UUID tenantId, String consumerKey, String name, Sender sender, byte @Nullable [] secret, boolean noted) {
    }

    Target find(UUID id) {
        return jdbc.sql("""
                        select s.tenant_id, c.key, s.name, s.sender, s.secret,
                               coalesce(s.last_received_at > now() - interval '1 minute'
                                        and s.last_received_at > coalesce(s.last_refused_at, '-infinity'), false) as noted
                        from source s join consumer c on c.id = s.consumer_id where s.id = :id""")
                .param("id", id)
                .query((rs, row) -> new Target(id, rs.getObject("tenant_id", UUID.class), rs.getString("key"),
                        rs.getString("name"), Sender.valueOf(rs.getString("sender")), rs.getBytes("secret"), rs.getBoolean("noted")))
                .optional().orElseThrow(() -> new NotFoundException("source"));
    }

    MessageService.Accepted receive(Target source, Incoming request) {
        if (source.secret() == null) {
            throw refuse(source, HttpStatus.UNAUTHORIZED, "the secret of the sender is not set yet");
        }
        try {
            source.sender().verify(request, new String(encryption.decrypt(source.secret(), source.id()), StandardCharsets.UTF_8), clock);
        } catch (BadSignatureException e) {
            throw refuse(source, HttpStatus.UNAUTHORIZED, e.getMessage());
        }
        String contentType = request.header(HttpHeaders.CONTENT_TYPE);
        if (contentType != null && contentType.startsWith("application/x-www-form-urlencoded")) {
            throw refuse(source, HttpStatus.UNSUPPORTED_MEDIA_TYPE,
                    "the body is a form; choose application/json as the content type at the sender");
        }
        JsonNode body = parse(source, request.body());
        String id = source.sender().id(request, body);
        MessageService.Accepted accepted;
        try {
            accepted = messages.acceptReceived(source.tenantId(), limits.of(source.tenantId()), source.consumerKey(),
                    eventType(source.name(), source.sender().type(request, body)), body,
                    id == null ? null : source.id() + "/" + shortId(id));
        } catch (ContentTooLargeException | MonthlyLimitException | TooManyRequestsException e) {
            note(source, e.getMessage());
            throw e;
        }
        if (!source.noted()) {
            jdbc.sql("update source set last_received_at = now() where id = :id").param("id", source.id()).update();
        }
        return accepted;
    }

    private JsonNode parse(Target source, byte[] body) {
        try {
            JsonNode node = json.readTree(body);
            if (!node.isMissingNode()) {
                // the message is one level deeper, and somebody has to be able to read it
                json.readTree(json.writeValueAsString(Envelope.of(json, UNKNOWN_EVENT, Instant.EPOCH, node)));
                return node;
            }
        } catch (JacksonException e) {
            // the same answer
        }
        throw refuse(source, HttpStatus.BAD_REQUEST, "the body is not valid JSON");
    }

    RefusedException refuse(Target source, HttpStatus status, String reason) {
        note(source, reason);
        return new RefusedException(status, reason);
    }

    /** Not for every request: whoever knows the address could otherwise keep the database busy. */
    private void note(Target source, String reason) {
        jdbc.sql("""
                        update source set last_refused_at = now(), last_refusal = :reason
                        where id = :id and (last_refused_at is null or last_refused_at < now() - interval '5 seconds'
                                            or last_refused_at <= last_received_at)""")
                .param("reason", reason).param("id", source.id()).update();
    }

    /** It becomes part of a key with a limited length, and from an unknown program it can be anything. */
    private static String shortId(String id) {
        return id.matches("[!-~]{1,100}") ? id : HexFormat.of().formatHex(Hashing.sha256(id));
    }

    /** {@code github} and {@code pull_request.opened}, or {@code shopify} and {@code products/update}. */
    static String eventType(String source, @Nullable String type) {
        String words = (type == null ? "" : type).replaceAll("[/:]", ".").replaceAll("[^A-Za-z0-9_.-]", "_")
                .replaceAll("\\.{2,}", ".").replaceAll("^\\.|\\.$", "");
        String name = source + "." + (words.isEmpty() ? UNKNOWN_EVENT : words);
        return name.length() <= EventTypes.MAX_LENGTH ? name : name.substring(0, EventTypes.MAX_LENGTH).replaceAll("\\.$", "");
    }
}
