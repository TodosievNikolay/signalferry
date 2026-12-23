package io.github.todosievnikolay.signalferry.account;

import java.io.Serializable;
import java.time.Duration;
import java.time.Instant;
import org.springframework.security.core.AuthenticatedPrincipal;

/**
 * Somebody who knows the password but has not entered the code of the second factor yet. It is a type of its own and
 * not a flag in {@link Member}: no page that expects a member can mistake it for one.
 */
record HalfSignedIn(Member member, Instant since) implements AuthenticatedPrincipal, Serializable {

    private static final Duration VALID_FOR = Duration.ofMinutes(10);

    boolean hasEnded() {
        return since.plus(VALID_FOR).isBefore(Instant.now());
    }

    /** The same name as that of the member, so a new password ends this session too, see {@link Sessions}. */
    @Override
    public String getName() {
        return member.getName();
    }
}
