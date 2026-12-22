package io.github.todosievnikolay.signalferry.account;

import io.github.todosievnikolay.signalferry.config.Hashing;
import java.net.InetAddress;
import java.time.Duration;
import java.util.HexFormat;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Slows down guessing passwords. The counters are in the database, so more nodes do not mean more guesses.
 *
 * <p>There is no limit for an email address alone: with one, anybody could lock somebody else out.
 */
@Component
class Throttle {

    static final int TRIES_PER_ACCOUNT = 10;
    static final int TRIES_PER_ADDRESS = 50;
    static final int SIGNUPS_PER_ADDRESS = 10;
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

    @Scheduled(fixedDelayString = "1h")
    void cleanUp() {
        jdbc.sql("delete from throttle where window_ends_at <= now()").update();
    }

    private int count(byte[] key) {
        return jdbc.sql("""
                        insert into throttle as t (key, tries, window_ends_at)
                        values (:key, 1, now() + :windowMs * interval '1 millisecond')
                        on conflict (key) do update set
                            tries = case when t.window_ends_at <= now() then 1 else t.tries + 1 end,
                            window_ends_at = case when t.window_ends_at <= now() then excluded.window_ends_at
                                                  else t.window_ends_at end
                        returning tries""")
                .param("key", key).param("windowMs", WINDOW.toMillis())
                .query(Integer.class).single();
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
