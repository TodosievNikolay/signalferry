package io.github.todosievnikolay.signalferry.account;

import java.util.Locale;
import java.util.regex.Pattern;

public final class Emails {

    static final int MAX_LENGTH = 254;
    /** Without the characters that would make a list or a comment out of one address. */
    private static final Pattern ADDRESS = Pattern.compile("[^@\\s,;:<>()\\[\\]\\\\\"]+@[^@\\s,;:<>()\\[\\]\\\\\"]+");

    private Emails() {
    }

    /** Not a full check, which is impossible: only the mailbox itself can prove that it exists. */
    public static boolean looksValid(String email) {
        return email.length() <= MAX_LENGTH && ADDRESS.matcher(email.strip()).matches();
    }

    /** One spelling for the unique index and for signing in. */
    static String normalise(String email) {
        // PostgreSQL cannot store the NUL character
        return email.replace("\0", "").strip().toLowerCase(Locale.ROOT);
    }
}
