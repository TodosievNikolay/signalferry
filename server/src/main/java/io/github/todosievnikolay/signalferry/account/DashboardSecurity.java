package io.github.todosievnikolay.signalferry.account;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.csrf.CookieCsrfTokenRepository;
import org.springframework.security.web.header.writers.ReferrerPolicyHeaderWriter.ReferrerPolicy;
import org.springframework.security.web.savedrequest.CookieRequestCache;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.session.web.http.CookieSerializer;
import org.springframework.session.web.http.DefaultCookieSerializer;

/**
 * The dashboard has cookies, the API has bearer tokens, and neither accepts the other: the filter chain of the API
 * never looks at the session, so a forged request from another website cannot use it there.
 */
@Configuration(proxyBeanMethods = false)
class DashboardSecurity {

    /** Only files of our own. Scripts or styles inside a page do not run, so injected text cannot do anything. */
    private static final String CONTENT_POLICY = "default-src 'none'; script-src 'self'; style-src 'self'; "
            + "img-src 'self' data:; connect-src 'self'; form-action 'self'; base-uri 'none'; frame-ancestors 'none'";

    @Bean
    @Order(0)
    SecurityFilterChain dashboardChain(HttpSecurity http, DashboardProperties properties) throws Exception {
        return http
                .securityMatcher("/", "/login", "/logout", "/signup", "/join/*", "/forgot-password", "/reset-password/*",
                        "/confirm-email/*", "/app", "/app/**", "/assets/**")
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers("/", "/login", "/signup", "/join/*", "/forgot-password", "/reset-password/*",
                                "/confirm-email/*", "/assets/**").permitAll()
                        .anyRequest().authenticated())
                .formLogin(form -> form
                        .loginPage("/login").usernameParameter("email").defaultSuccessUrl("/app")
                        .failureHandler((request, response, exception) -> response.sendRedirect(
                                exception instanceof LockedException ? "/login?throttled" : "/login?wrong")))
                .logout(logout -> logout.logoutUrl("/logout").logoutSuccessUrl("/login?out"))
                // both in cookies: a session in the database for every visitor of the login page would be a gift to bots
                .csrf(csrf -> csrf.csrfTokenRepository(csrfTokens(properties)))
                .requestCache(cache -> cache.requestCache(requestCache(properties)))
                .exceptionHandling(handling -> handling.accessDeniedHandler(DashboardSecurity::denied))
                .headers(headers -> headers
                        .contentSecurityPolicy(policy -> policy.policyDirectives(CONTENT_POLICY))
                        // links for joining or for a new password are secrets
                        .referrerPolicy(referrer -> referrer.policy(ReferrerPolicy.NO_REFERRER)))
                .build();
    }

    @Bean
    CookieSerializer sessionCookie(DashboardProperties properties) {
        DefaultCookieSerializer cookie = new DefaultCookieSerializer();
        cookie.setCookieName("SF_SESSION");
        cookie.setUseHttpOnlyCookie(true);
        cookie.setSameSite("Lax");
        cookie.setUseSecureCookie(properties.https());
        return cookie;
    }

    private static CookieCsrfTokenRepository csrfTokens(DashboardProperties properties) {
        CookieCsrfTokenRepository repository = new CookieCsrfTokenRepository();
        repository.setCookieName("SF_CSRF");
        repository.setCookiePath("/");
        repository.setCookieCustomizer(cookie -> cookie.httpOnly(true).sameSite("Lax").secure(properties.https()));
        return repository;
    }

    /** Brings people back to the page they wanted before they had to sign in. */
    private static CookieRequestCache requestCache(DashboardProperties properties) {
        CookieRequestCache cache = new CookieRequestCache();
        cache.setRequestMatcher(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/app/**"));
        cache.setCookieCustomizer(cookie -> {
            cookie.setAttribute("SameSite", "Lax");
            cookie.setSecure(properties.https());
        });
        return cache;
    }

    /** Usually a form that was open for longer than the session. */
    private static void denied(HttpServletRequest request, HttpServletResponse response, AccessDeniedException e)
            throws IOException {
        // the request itself does not know the person yet: tokens of forms are checked before that filter
        if (SecurityContextHolder.getContext().getAuthentication() == null) {
            response.sendRedirect("/login?expired");
        } else {
            response.sendError(HttpStatus.FORBIDDEN.value());
        }
    }
}
