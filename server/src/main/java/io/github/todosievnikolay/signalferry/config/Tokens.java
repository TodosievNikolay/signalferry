package io.github.todosievnikolay.signalferry.config;

import java.security.SecureRandom;
import java.util.Base64;

/** Secrets for links. The database gets only their hash, see {@link Hashing}. */
public final class Tokens {

    private static final SecureRandom RANDOM = new SecureRandom();

    private Tokens() {
    }

    /** 256 random bits: nobody can guess one, so the pages behind such links need no limit for tries. */
    public static String next() {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
    }
}
