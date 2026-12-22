package io.github.todosievnikolay.signalferry.account;

import java.util.Locale;

final class Emails {

    static final int MAX_LENGTH = 254;

    private Emails() {
    }

    /** One spelling for the unique index and for signing in. */
    static String normalise(String email) {
        // PostgreSQL cannot store the NUL character
        return email.replace("\0", "").strip().toLowerCase(Locale.ROOT);
    }
}
