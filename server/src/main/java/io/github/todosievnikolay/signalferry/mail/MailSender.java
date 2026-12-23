package io.github.todosievnikolay.signalferry.mail;

import io.github.todosievnikolay.signalferry.encryption.Encryption;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Brings stored emails to the mail server, and tries again when it is out of reach.
 *
 * <p>No transaction is open while it talks to the mail server. If a node dies in between, another one sends the email
 * again after the lease. Both copies have the same Message-ID, so many mailboxes show only one.
 */
@Component
class MailSender {

    private static final Logger log = LoggerFactory.getLogger(MailSender.class);
    private static final Duration LEASE = Duration.ofMinutes(2);
    private static final Duration FIRST_DELAY = Duration.ofMinutes(1);
    private static final Duration MAX_DELAY = Duration.ofHours(1);

    private final JdbcClient jdbc;
    private final Encryption encryption;
    private final Mails mails;
    private final SmtpClient smtp;
    private final MeterRegistry metrics;

    MailSender(JdbcClient jdbc, Encryption encryption, Mails mails, SmtpClient smtp, MeterRegistry metrics) {
        this.jdbc = jdbc;
        this.encryption = encryption;
        this.mails = mails;
        this.smtp = smtp;
        this.metrics = metrics;
    }

    private record Claimed(UUID id, String recipient, String subject, byte[] body, int attempts) {
    }

    @Scheduled(fixedDelayString = "${signalferry.mail.poll-interval}")
    void sendAll() {
        if (!mails.enabled()) {
            return;
        }
        int late = jdbc.sql("delete from mail where expires_at <= now()").update();
        if (late > 0) {
            log.warn("Dropped {} emails that were not sent in time", late);
            count("dropped", late);
        }
        while (!Thread.currentThread().isInterrupted()) {
            Optional<Claimed> next = claim();
            if (next.isEmpty() || !send(next.get())) {
                return;
            }
        }
    }

    private Optional<Claimed> claim() {
        return jdbc.sql("""
                        update mail set attempts = attempts + 1, next_attempt_at = now() + :leaseMs * interval '1 millisecond'
                        where id = (select id from mail where next_attempt_at <= now() and expires_at > now()
                                    order by next_attempt_at limit 1 for update skip locked)
                        returning id, recipient, subject, body, attempts""")
                .param("leaseMs", LEASE.toMillis())
                .query((rs, row) -> new Claimed(rs.getObject("id", UUID.class), rs.getString("recipient"),
                        rs.getString("subject"), rs.getBytes("body"), rs.getInt("attempts")))
                .optional();
    }

    /** @return false if the others should wait too, because probably the mail server itself has a problem */
    private boolean send(Claimed mail) {
        try {
            String text = new String(encryption.decrypt(mail.body(), mail.id()), StandardCharsets.UTF_8);
            smtp.send(mail.id(), mail.recipient(), mail.subject(), text);
        } catch (SmtpClient.RefusedAddressException e) {
            delete(mail);
            log.warn("Email {} is dropped, the address was refused: {}", mail.id(), e.getMessage());
            count("dropped", 1);
            return true;
        } catch (Exception e) {
            Duration delay = delay(mail.attempts());
            jdbc.sql("update mail set next_attempt_at = now() + :delayMs * interval '1 millisecond' where id = :id")
                    .param("delayMs", delay.toMillis()).param("id", mail.id()).update();
            log.warn("Email {} could not be sent, next attempt in {}: {}", mail.id(), delay, e.toString());
            count("postponed", 1);
            return false;
        }
        delete(mail);
        count("sent", 1);
        return true;
    }

    static Duration delay(int attempts) {
        Duration delay = FIRST_DELAY.multipliedBy(1L << Math.min(attempts - 1, 10));
        return delay.compareTo(MAX_DELAY) < 0 ? delay : MAX_DELAY;
    }

    private void delete(Claimed mail) {
        jdbc.sql("delete from mail where id = :id").param("id", mail.id()).update();
    }

    private void count(String result, int amount) {
        metrics.counter("signalferry.mails", "result", result).increment(amount);
    }
}
