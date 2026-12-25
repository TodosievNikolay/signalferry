package io.github.todosievnikolay.signalferry.account;

import io.github.todosievnikolay.signalferry.activity.Action;
import io.github.todosievnikolay.signalferry.activity.ActivityLog;
import io.github.todosievnikolay.signalferry.encryption.Encryption;
import io.github.todosievnikolay.signalferry.config.Hashing;
import io.github.todosievnikolay.signalferry.web.ConflictException;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import java.security.SecureRandom;
import java.time.Instant;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.UUID;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.UriUtils;

/**
 * The code from an app on the phone that signing in asks for after the password, and the recovery codes that replace
 * the phone. The methods that check a code have no transaction around them: a wrong try must stay counted.
 */
@Service
public class SecondFactors {

    static final int RECOVERY_CODES = 10;
    private static final int RECOVERY_CODE_LENGTH = 16;
    /** Without characters that look alike on paper. 16 of them are 79 random bits, so a plain hash is enough. */
    private static final String RECOVERY_ALPHABET = "abcdefghjkmnpqrstuvwxyz23456789";
    private static final Pattern APP_CODE = Pattern.compile("[0-9]{6}");
    private static final String ISSUER = "SignalFerry";

    private final JdbcClient jdbc;
    private final AccountService accounts;
    private final Sessions sessions;
    private final Encryption encryption;
    private final Throttle throttle;
    private final TransactionTemplate transaction;
    private final SecureRandom random = new SecureRandom();
    private final ActivityLog log;

    SecondFactors(JdbcClient jdbc, AccountService accounts, Sessions sessions, Encryption encryption,
            Throttle throttle, TransactionTemplate transaction, ActivityLog log) {
        this.jdbc = jdbc;
        this.accounts = accounts;
        this.sessions = sessions;
        this.encryption = encryption;
        this.throttle = throttle;
        this.transaction = transaction;
        this.log = log;
    }

    public enum Check {
        RIGHT(""),
        WRONG("This code is wrong, or it has been used already. Wait for the next one in your app."),
        TOO_MANY("Too many wrong codes. For up to a day only a recovery code works.");

        private final String problem;

        Check(String problem) {
            this.problem = problem;
        }

        public String problem() {
            return problem;
        }
    }

    /**
     * What the app on the phone needs. It is shown once.
     *
     * @param key the secret for typing, in groups of four
     * @param uri the same for the QR code, with the name of the account
     */
    public record Setup(String key, String uri, QrCode qr) {
    }

    /** @param codes empty unless the check was right */
    public record Renewed(Check check, List<String> codes) {
    }

    public boolean isActive(UUID memberId) {
        return jdbc.sql("select count(*) from second_factor where member_id = :id and confirmed_at is not null")
                .param("id", memberId).query(Integer.class).single() > 0;
    }

    public int recoveryCodesLeft(UUID memberId) {
        return jdbc.sql("select count(*) from recovery_code where member_id = :id").param("id", memberId)
                .query(Integer.class).single();
    }

    /** Asks for the password, so nobody can lock the member out from a computer that was left unlocked. */
    public Setup start(Member member, String password) {
        accounts.requirePassword(member, password);
        byte[] secret = Totp.newSecret();
        int stored = jdbc.sql("""
                        insert into second_factor as f (member_id, secret) values (:id, :secret)
                        on conflict (member_id) do update set secret = excluded.secret, created_at = now()
                            where f.confirmed_at is null""")
                .param("id", member.id()).param("secret", encryption.encrypt(secret, member.id())).update();
        if (stored == 0) {
            throw new ConflictException("The second factor is on already.");
        }
        String key = Totp.base32(secret);
        String uri = "otpauth://totp/%s:%s?secret=%s&issuer=%s".formatted(ISSUER,
                UriUtils.encode(member.email(), "UTF-8"), key, ISSUER);
        return new Setup(key.replaceAll("(.{4})(?!$)", "$1 "), uri, QrCode.of(uri));
    }

    /**
     * The first code shows that the app is set up; only then signing in asks for one.
     *
     * @param sessionId the session that stays; the others were opened without a code
     * @return the recovery codes, or nothing if the code is wrong
     */
    public Optional<List<String>> confirm(Member member, String code, String sessionId) {
        return Optional.ofNullable(transaction.execute(status -> {
            // locked, because somebody could start again in another window at the same moment
            byte[] encrypted = jdbc.sql("""
                            select secret from second_factor
                            where member_id = :id and confirmed_at is null and created_at > now() - interval '1 hour'
                            for update""")
                    .param("id", member.id()).query(byte[].class).optional().orElseThrow(SecondFactors::setupEnded);
            OptionalLong step = Totp.find(encryption.decrypt(encrypted, member.id()), normalise(code), Instant.now());
            if (step.isEmpty()) {
                return null;
            }
            jdbc.sql("update second_factor set confirmed_at = now(), last_step = :step where member_id = :id")
                    .param("id", member.id()).param("step", step.getAsLong()).update();
            sessions.endAllExcept(member.id(), sessionId);
            log.add(member.tenantId(), Action.SECOND_FACTOR_ON, member.id(), member.email(), "");
            accounts.tell(member.id(), "Second factor turned on", """
                    from now on, signing in to your SignalFerry account needs a code from your phone after the password. \
                    Keep the recovery codes in a safe place: they replace the phone if you lose it.

                    If it was not you who turned this on, set a new password at once and ask an owner of your team or \
                    the operator of the server for help.""");
            return replaceRecoveryCodes(member.id());
        }));
    }

    /** @param input a code from the app or a recovery code, with or without spaces and dashes */
    Check check(UUID memberId, String input) {
        String code = normalise(input);
        return APP_CODE.matcher(code).matches() ? checkAppCode(memberId, code) : useRecoveryCode(memberId, code);
    }

    public Check turnOff(Member member, String input) {
        Check check = check(member.id(), input);
        if (check == Check.RIGHT) {
            transaction.executeWithoutResult(status -> {
                delete(member.id());
                log.add(member.tenantId(), Action.SECOND_FACTOR_OFF, member.id(), member.email(), "");
                accounts.tell(member.id(), "Second factor turned off", """
                        signing in to your SignalFerry account needs only the password again.

                        If it was not you who turned this off, set a new password at once.""");
            });
        }
        return check;
    }

    public Renewed renewRecoveryCodes(Member member, String input) {
        Check check = check(member.id(), input);
        return new Renewed(check, check == Check.RIGHT
                ? transaction.execute(status -> {
                    log.add(member.tenantId(), Action.RECOVERY_CODES_REPLACED, member.id(), member.email(), "");
                    return replaceRecoveryCodes(member.id());
                }) : List.of());
    }

    /**
     * Demands one from everybody in the team. Whoever has none can go on only after setting it up. The owner needs one first:
     * nobody should have to do what the owner has not tried, and the owner must not be the first who cannot go on.
     */
    @Transactional
    public void require(Member owner) {
        if (!isActive(owner.id())) {
            throw new ConflictException("Turn on your own second factor first.");
        }
        if (setRequired(owner.tenantId(), true)) {
            log.add(owner.tenantId(), Action.SECOND_FACTOR_REQUIRED, null, "", "");
        }
    }

    /** Needs a code like everything that makes accounts less safe. Everybody keeps the second factor they have. */
    public Check stopRequiring(Member owner, String input) {
        Check check = check(owner.id(), input);
        if (check == Check.RIGHT) {
            transaction.executeWithoutResult(status -> {
                if (setRequired(owner.tenantId(), false)) {
                    log.add(owner.tenantId(), Action.SECOND_FACTOR_OPTIONAL, null, "", "");
                }
            });
        }
        return check;
    }

    /** @return whether that has changed anything */
    private boolean setRequired(UUID tenantId, boolean required) {
        return jdbc.sql("""
                        update tenant set second_factor_required = :required
                        where id = :id and second_factor_required <> :required""")
                .param("required", required).param("id", tenantId).update() == 1;
    }

    /** For an operator, when somebody has lost the phone and the recovery codes. */
    @Transactional
    void reset(String email) {
        Member member = accounts.credentials(email).map(AccountService.Credentials::member)
                .orElseThrow(() -> new NotFoundException("account"));
        if (delete(member.id()) == 0) {
            throw new NotFoundException("second factor");
        }
        log.add(member.tenantId(), Action.SECOND_FACTOR_OFF, member.id(), member.email(), "");
        accounts.tell(member.id(), "Second factor turned off", """
                the operator of the server has turned off the second factor of your SignalFerry account. Signing in needs \
                only the password until you turn it on again. If your team requires one, you are asked to do that first.

                If you did not ask for this, set a new password at once.""");
    }

    /**
     * Six digits can be guessed, so the tries of a whole day are limited, wherever they come from. Whoever gets here
     * knows the password already, and the real member can still use a recovery code.
     */
    private Check checkAppCode(UUID memberId, String code) {
        int tries = throttle.countCode(memberId);
        if (tries > Throttle.CODES_PER_MEMBER) {
            return Check.TOO_MANY;
        }
        if (acceptAppCode(memberId, code)) {
            throttle.codeWasRight(memberId);
            return Check.RIGHT;
        }
        if (tries == Throttle.CODES_PER_MEMBER) {
            transaction.executeWithoutResult(status -> accounts.tell(memberId, "Too many wrong codes", """
                    somebody has entered %d wrong codes for your SignalFerry account within a day. Whoever it was \
                    probably knows your password. If it was not you, set a new one now.

                    Codes from your app are not accepted for up to a day. Recovery codes still work."""
                    .formatted(Throttle.CODES_PER_MEMBER)));
        }
        return Check.WRONG;
    }

    private boolean acceptAppCode(UUID memberId, String code) {
        Optional<byte[]> encrypted = jdbc.sql(
                        "select secret from second_factor where member_id = :id and confirmed_at is not null")
                .param("id", memberId).query(byte[].class).optional();
        if (encrypted.isEmpty()) {
            return false;
        }
        OptionalLong step = Totp.find(encryption.decrypt(encrypted.get(), memberId), code, Instant.now());
        // whoever has watched somebody type the code cannot use it again
        return step.isPresent() && jdbc.sql("""
                        update second_factor set last_step = :step
                        where member_id = :id and confirmed_at is not null and last_step < :step""")
                .param("id", memberId).param("step", step.getAsLong()).update() == 1;
    }

    private Check useRecoveryCode(UUID memberId, String code) {
        return Boolean.TRUE.equals(transaction.execute(status -> {
            boolean used = jdbc.sql("delete from recovery_code where member_id = :id and code_hash = :hash")
                    .param("id", memberId).param("hash", hash(memberId, code)).update() == 1;
            if (used) {
                accounts.tell(memberId, "A recovery code was used", """
                        somebody has just used a recovery code of your SignalFerry account in place of the phone. \
                        Codes that are left: %d.

                        If it was not you, set a new password at once and create new recovery codes."""
                        .formatted(recoveryCodesLeft(memberId)));
            }
            return used;
        })) ? Check.RIGHT : Check.WRONG;
    }

    private List<String> replaceRecoveryCodes(UUID memberId) {
        jdbc.sql("delete from recovery_code where member_id = :id").param("id", memberId).update();
        List<String> codes = Stream.generate(this::newRecoveryCode).limit(RECOVERY_CODES).toList();
        for (String code : codes) {
            jdbc.sql("insert into recovery_code (member_id, code_hash) values (:id, :hash)")
                    .param("id", memberId).param("hash", hash(memberId, normalise(code))).update();
        }
        return codes;
    }

    private String newRecoveryCode() {
        String code = random.ints(RECOVERY_CODE_LENGTH, 0, RECOVERY_ALPHABET.length())
                .mapToObj(i -> String.valueOf(RECOVERY_ALPHABET.charAt(i))).collect(Collectors.joining());
        return code.replaceAll("(.{4})(?!$)", "$1-");
    }

    private int delete(UUID memberId) {
        return jdbc.sql("delete from second_factor where member_id = :id").param("id", memberId).update();
    }

    private static byte[] hash(UUID memberId, String code) {
        return Hashing.sha256(memberId + "\n" + code);
    }

    private static String normalise(String input) {
        return input.replaceAll("[\\s-]", "").toLowerCase(Locale.ROOT);
    }

    private static ConflictException setupEnded() {
        return new ConflictException("This setup has ended. Start again in your account.");
    }
}
