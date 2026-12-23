package io.github.todosievnikolay.signalferry.web;

import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configurers.HeadersConfigurer;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;

/** What the dashboard and the portal have in common. */
public final class PageSecurity {

    /** Only files of our own. Scripts or styles inside a page do not run, so injected text cannot do anything. */
    private static final String CONTENT_POLICY = "default-src 'none'; script-src 'self'; style-src 'self'; "
            + "img-src 'self' data:; connect-src 'self'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'";

    private PageSecurity() {
    }

    public static void headers(HeadersConfigurer<HttpSecurity> headers) {
        headers.contentSecurityPolicy(policy -> policy.policyDirectives(CONTENT_POLICY))
                // links for joining, for a new password or into the portal are secrets
                .referrerPolicy(referrer -> referrer.policy(ReferrerPolicy.NO_REFERRER));
    }

    /** In a cookie: a session in the database for every visitor of the login page would be a gift to bots. */
    public static CookieCsrfTokenRepository csrfTokens(String cookieName, String path, boolean https) {
        CookieCsrfTokenRepository repository = new CookieCsrfTokenRepository();
        repository.setCookieName(cookieName);
        repository.setCookiePath(path);
        repository.setCookieCustomizer(cookie -> cookie.httpOnly(true).sameSite("Lax").secure(https));
        return repository;
    }
}
