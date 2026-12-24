package io.github.todosievnikolay.signalferry.account;

import io.github.todosievnikolay.signalferry.config.Hashing;
import java.net.InetAddress;
import java.time.Duration;
import java.util.HexFormat;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Slows down guessing passwords and codes, and keeps strangers from using our emails to bother somebody. The counters
 * are in the database, so more nodes do not mean more guesses.
 *
 * <p>There is no limit for an email address alone: with one, anybody could lock somebody else out.
 */
@Component
public class Throttle {

    static final int TRIES_PER_ACCOUNT = 10;
    static final int TRIES_PER_ADDRESS = 50;
    static final int SIGNUPS_PER_ADDRESS = 10;
    static final int FORGOTTEN_PER_ADDRESS = 10;
    static final int MAILS_PER_MAILBOX = 5;
    static final int INVITATIONS_PER_TENANT = 20;
    static final int PASSWORD_CHECKS_PER_MEMBER = 10;
    public static final int PORTAL_SENDINGS_PER_CONSUMER = 60;
    /** Of all visitors together: enough for a busy day, and too little to fill the disk. */
    public static final int DEMO_CLICKS = 1000;
    static final int DEMO_CLICKS_PER_ADDRESS = 60;
    /** Within a day. A guess is right in 3 of 1,000,000 cases, so a year of guessing succeeds in about 3 of 100. */
    static final int CODES_PER_MEMBER = 30;
    private static final Duration WINDOW = Duration.ofMinutes(15);

    private final JdbcClient jdbc;

    Throttle(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Counts the try before the password is checked; many parallel tries could slip through otherwise. */
    boolean allowSignIn(String email, String address) {
        boolean account = count(accountKey(email, address)) <= TRIES_PER_ACCOUNT;
        boolean source = count(addressKey(address)) <= TRIES_PER_ADDRESS;
        return account && source;
    }

    /** A successful sign-in was no guess. */
    void signedIn(String email, String address) {
        jdbc.sql("delete from throttle where key = :key").param("key", accountKey(email, address)).update();
        jdbc.sql("update throttle set tries = greatest(tries - 1, 0) where key = :key")
                .param("key", addressKey(address)).update();
    }

    boolean allowSignUp(String address) {
        return count(Hashing.sha256("signup\n" + network(address))) <= SIGNUPS_PER_ADDRESS;
    }

    /** Requests for a new password. */
    boolean allowForgotten(String address) {
        return count(Hashing.sha256("forgotten\n" + network(address))) <= FORGOTTEN_PER_ADDRESS;
    }

    /** Emails in one hour that anybody can cause, wherever the requests come from. */
    boolean allowMail(String email) {
        return count(Hashing.sha256("mail\n" + email), Duration.ofHours(1)) <= MAILS_PER_MAILBOX;
    }

    boolean allowInvitation(UUID tenantId) {
        return count(Hashing.sha256("invitation\n" + tenantId), Duration.ofDays(1)) <= INVITATIONS_PER_TENANT;
    }

    /** Test events and repeated deliveries that a customer starts in the portal. */
    public boolean allowPortalSending(UUID consumerId) {
        return count(Hashing.sha256("portal\n" + consumerId)) <= PORTAL_SENDINGS_PER_CONSUMER;
    }

    /** The start page writes into the database for people whom nobody knows. */
    public boolean allowDemo(String address) {
        return count(Hashing.sha256("demo\n" + network(address))) <= DEMO_CLICKS_PER_ADDRESS
                && count(Hashing.sha256("demo")) <= DEMO_CLICKS;
    }

    /** For members who are signed in and enter their password once more. */
    boolean allowPasswordCheck(UUID memberId) {
        return count(passwordKey(memberId)) <= PASSWORD_CHECKS_PER_MEMBER;
    }

    void passwordWasRight(UUID memberId) {
        jdbc.sql("delete from throttle where key = :key").param("key", passwordKey(memberId)).update();
    }

    /** @return how many codes from the app were wrong or are being checked, with this one */
    int countCode(UUID memberId) {
        return count(codeKey(memberId), Duration.ofDays(1));
    }

    /** Only takes back its own try: the wrong ones may be from somebody else who goes on guessing. */
    void codeWasRight(UUID memberId) {
        jdbc.sql("update throttle set tries = greatest(tries - 1, 0) where key = :key")
                .param("key", codeKey(memberId)).update();
    }

    @Scheduled(fixedDelayString = "1h")
    void cleanUp() {
        jdbc.sql("delete from throttle where window_ends_at <= now()").update();
    }

    private int count(byte[] key) {
        return count(key, WINDOW);
    }

    private int count(byte[] key, Duration window) {
        return jdbc.sql("""
                        insert into throttle as t (key, tries, window_ends_at)
                        values (:key, 1, now() + :windowMs * interval '1 millisecond')
                        on conflict (key) do update set
                            tries = case when t.window_ends_at <= now() then 1 else t.tries + 1 end,
                            window_ends_at = case when t.window_ends_at <= now() then excluded.window_ends_at
                                                  else t.window_ends_at end
                        returning tries""")
                .param("key", key).param("windowMs", window.toMillis())
                .query(Integer.class).single();
    }

    private static byte[] passwordKey(UUID memberId) {
        return Hashing.sha256("password\n" + memberId);
    }

    private static byte[] codeKey(UUID memberId) {
        return Hashing.sha256("code\n" + memberId);
    }

    private static byte[] accountKey(String email, String address) {
        return Hashing.sha256("account\n" + email + "\n" + network(address));
    }

    private static byte[] addressKey(String address) {
        return Hashing.sha256("address\n" + network(address));
    }

    /** With IPv6 one customer gets a whole /64 network, so single addresses mean nothing. */
    static String network(String address) {
        byte[] bytes;
        try {
            bytes = InetAddress.ofLiteral(address).getAddress();
        } catch (IllegalArgumentException notAnAddress) {
            return address;
        }
        return HexFormat.of().formatHex(bytes, 0, bytes.length == 16 ? 8 : bytes.length);
    }
}
