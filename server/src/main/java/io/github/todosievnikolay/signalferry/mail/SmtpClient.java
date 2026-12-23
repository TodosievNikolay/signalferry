package io.github.todosievnikolay.signalferry.mail;

import io.github.todosievnikolay.signalferry.config.SignalFerryProperties;
import io.github.todosievnikolay.signalferry.config.SignalFerryProperties.Mail.Security;
import jakarta.mail.Message;
import jakarta.mail.MessagingException;
import jakarta.mail.Session;
import jakarta.mail.Transport;
import jakarta.mail.internet.AddressException;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import java.net.IDN;
import java.util.Date;
import java.util.Properties;
import java.util.UUID;
import org.eclipse.angus.mail.smtp.SMTPAddressFailedException;
import org.jspecify.annotations.Nullable;
import org.springframework.stereotype.Component;

/** Hands one email to the mail server. */
@Component
class SmtpClient {

    /** The library waits forever by default. */
    private static final String TIMEOUT_MS = "10000";

    private final SignalFerryProperties.Mail settings;
    private final @Nullable InternetAddress from;
    private final Session session;

    SmtpClient(SignalFerryProperties properties) throws AddressException {
        this.settings = properties.mail();
        this.from = settings.enabled() ? new InternetAddress(settings.from(), true) : null;
        this.session = Session.getInstance(sessionProperties());
    }

    /** Trying again is pointless: there is no such mailbox. */
    static class RefusedAddressException extends Exception {

        RefusedAddressException(Exception cause) {
            super(cause.getMessage(), cause);
        }
    }

    private Properties sessionProperties() {
        Properties result = new Properties();
        result.setProperty("mail.smtp.connectiontimeout", TIMEOUT_MS);
        result.setProperty("mail.smtp.timeout", TIMEOUT_MS);
        result.setProperty("mail.smtp.writetimeout", TIMEOUT_MS);
        result.setProperty("mail.smtp.auth", String.valueOf(settings.username() != null && !settings.username().isBlank()));
        result.setProperty("mail.smtp.ssl.enable", String.valueOf(settings.security() == Security.TLS));
        result.setProperty("mail.smtp.starttls.enable", String.valueOf(settings.security() == Security.STARTTLS));
        // without this the library goes on unencrypted if somebody in between hides the offer of the server
        result.setProperty("mail.smtp.starttls.required", String.valueOf(settings.security() == Security.STARTTLS));
        result.setProperty("mail.smtp.ssl.checkserveridentity", "true");
        if (from != null) {
            // otherwise the name of this computer goes out with every email
            result.setProperty("mail.smtp.localhost", domain(from));
        }
        return result;
    }

    void send(UUID id, String recipient, String subject, String text) throws MessagingException, RefusedAddressException {
        MimeMessage message = new MimeMessage(session);
        message.setFrom(from);
        message.setRecipient(Message.RecipientType.TO, address(recipient));
        message.setSubject(subject, "UTF-8");
        message.setText(text, "UTF-8");
        message.setSentDate(new Date());
        // keeps "I am on holiday" answers away
        message.setHeader("Auto-Submitted", "auto-generated");
        message.saveChanges();
        message.setHeader("Message-ID", "<" + id + "@" + domain(from) + ">");

        Transport transport = session.getTransport("smtp");
        try {
            transport.connect(settings.host(), settings.port(), settings.username(), settings.password());
            transport.sendMessage(message, message.getAllRecipients());
        } catch (MessagingException e) {
            if (isAddressRefused(e)) {
                throw new RefusedAddressException(e);
            }
            throw e;
        } finally {
            close(transport);
        }
    }

    /** The server has already accepted the email or refused it; a failed goodbye changes nothing. */
    private static void close(Transport transport) {
        try {
            transport.close();
        } catch (MessagingException ignored) {
            // nothing to rescue
        }
    }

    private static InternetAddress address(String recipient) throws RefusedAddressException {
        try {
            int at = recipient.lastIndexOf('@');
            return new InternetAddress(recipient.substring(0, at + 1) + IDN.toASCII(recipient.substring(at + 1)), true);
        } catch (AddressException | IllegalArgumentException e) {
            throw new RefusedAddressException(e);
        }
    }

    private static boolean isAddressRefused(MessagingException e) {
        for (Exception cause = e; cause != null;
                cause = cause instanceof MessagingException next ? next.getNextException() : null) {
            if (cause instanceof SMTPAddressFailedException refused && refused.getReturnCode() >= 500) {
                return true;
            }
        }
        return false;
    }

    private static String domain(InternetAddress address) {
        return address.getAddress().substring(address.getAddress().lastIndexOf('@') + 1);
    }
}
