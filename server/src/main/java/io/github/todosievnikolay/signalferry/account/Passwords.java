package io.github.todosievnikolay.signalferry.account;

import java.nio.charset.StandardCharsets;
import java.util.Optional;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Component;

@Component
public class Passwords {

    public static final int MIN_LENGTH = 12;
    /** BCrypt looks at no more than this. */
    private static final int MAX_BYTES = 72;

    private final PasswordEncoder encoder = new BCryptPasswordEncoder(12);
    private final String hashOfNobody = encoder.encode(UUID.randomUUID().toString());

    /** What is wrong with a new password. Only the length counts: rules about symbols make people choose worse ones. */
    public static Optional<String> problem(@Nullable String password) {
        if (password == null || password.length() < MIN_LENGTH) {
            return Optional.of("Use at least " + MIN_LENGTH + " characters.");
        }
        if (password.getBytes(StandardCharsets.UTF_8).length > MAX_BYTES) {
            return Optional.of("This password is too long: " + MAX_BYTES + " bytes are the limit.");
        }
        return Optional.empty();
    }

    String hash(String password) {
        return encoder.encode(password);
    }

    /** Takes equally long without a hash, so the answer time does not reveal which accounts exist. */
    boolean matches(String password, @Nullable String hash) {
        boolean matches = encoder.matches(password, hash == null ? hashOfNobody : hash);
        return hash != null && matches;
    }
}
