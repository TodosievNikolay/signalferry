package io.github.todosievnikolay.signalferry.account;

import io.github.todosievnikolay.signalferry.web.PageSecurity;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.LockedException;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.session.web.http.CookieSerializer;
import org.springframework.session.web.http.DefaultCookieSerializer;

/**
 * The dashboard has cookies, the API has bearer tokens, and neither accepts the other: the filter chain of the API
 * never looks at the session, so a forged request from another website cannot use it there.
 */
@Configuration(proxyBeanMethods = false)
class DashboardSecurity {

    @Bean
    @Order(0)
    SecurityFilterChain dashboardChain(HttpSecurity http, DashboardProperties properties, SignIn signIn) throws Exception {
        return http
                .securityMatcher("/", "/login", SignIn.CODE_PAGE, "/logout", "/signup", "/join/*", "/forgot-password",
                        "/reset-password/*", "/confirm-email/*", "/app", "/app/**", "/assets/**")
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers("/", "/login", SignIn.CODE_PAGE, "/signup", "/join/*", "/forgot-password",
                                "/reset-password/*", "/confirm-email/*", "/assets/**").permitAll()
                        // "authenticated" would let people in who still owe the code of the second factor
                        .anyRequest().access((authentication, request) ->
                                new AuthorizationDecision(authentication.get().getPrincipal() instanceof Member)))
                .formLogin(form -> form
                        .loginPage("/login").usernameParameter("email").successHandler(signIn)
                        .failureHandler((request, response, exception) -> response.sendRedirect(
                                exception instanceof LockedException ? "/login?throttled" : "/login?wrong")))
                .logout(logout -> logout.logoutUrl("/logout").logoutSuccessUrl("/login?out"))
                .csrf(csrf -> csrf.csrfTokenRepository(PageSecurity.csrfTokens("SF_CSRF", "/", properties.https())))
                // a cookie as well, for the same reason
                .requestCache(cache -> cache.requestCache(signIn.requestCache()))
                .exceptionHandling(handling -> handling.accessDeniedHandler(DashboardSecurity::denied))
                .headers(PageSecurity::headers)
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

    /** Usually a form that was open for longer than the session, or somebody who still has to enter a code. */
    private static void denied(HttpServletRequest request, HttpServletResponse response, AccessDeniedException e)
            throws IOException {
        // the request itself does not know the person yet: tokens of forms are checked before that filter
        Authentication authentication = SecurityContextHolder.getContext().getAuthentication();
        if (authentication == null) {
            response.sendRedirect("/login?expired");
        } else if (authentication.getPrincipal() instanceof HalfSignedIn) {
            response.sendRedirect(SignIn.CODE_PAGE);
        } else {
            response.sendError(HttpStatus.FORBIDDEN.value());
        }
    }
}
