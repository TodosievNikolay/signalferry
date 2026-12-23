package io.github.todosievnikolay.signalferry.mail;

import io.github.todosievnikolay.signalferry.encryption.Encryption;
import io.github.todosievnikolay.signalferry.config.Ids;
import io.github.todosievnikolay.signalferry.config.SignalFerryProperties;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Emails to people who use the dashboard.
 *
 * <p>They are stored first and sent by {@link MailSender} a moment later. So an email belongs to the transaction of its
 * reason: no invitation without a letter, no letter for an invitation that was rolled back, and nobody waits for a slow
 * mail server.
 */
@Component
public class Mails {

    private static final int MAX_SUBJECT = 150;

    private final JdbcClient jdbc;
    private final Encryption encryption;
    private final boolean enabled;

    Mails(JdbcClient jdbc, Encryption encryption, SignalFerryProperties properties) {
        this.jdbc = jdbc;
        this.encryption = encryption;
        this.enabled = properties.mail().enabled();
    }

    /** False without a mail server. Then people have to pass links on themselves. */
    public boolean enabled() {
        return enabled;
    }

    /**
     * @param text      one line for each paragraph, so that phones can break it where they like
     * @param usefulFor after this time the email is dropped, even if the mail server never accepted it
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void send(String recipient, String subject, String text, Duration usefulFor) {
        if (!enabled) {
            throw new IllegalStateException("there is no mail server");
        }
        UUID id = Ids.next();
        jdbc.sql("""
                        insert into mail (id, recipient, subject, body, expires_at)
                        values (:id, :recipient, :subject, :body, now() + :usefulMs * interval '1 millisecond')""")
                .param("id", id).param("recipient", recipient).param("subject", oneLine(subject, MAX_SUBJECT))
                .param("body", encryption.encrypt(text.getBytes(StandardCharsets.UTF_8), id))
                .param("usefulMs", usefulFor.toMillis()).update();
    }

    /**
     * For names that strangers have chosen: with line breaks they could add paragraphs of their own to an email that
     * comes from us.
     */
    public static String oneLine(String text, int maxLength) {
        String line = text.replaceAll("[\\p{Cntrl}\\p{Zl}\\p{Zp}\\s]+", " ").strip();
        return line.length() <= maxLength ? line : line.substring(0, maxLength - 1).strip() + "…";
    }
}
