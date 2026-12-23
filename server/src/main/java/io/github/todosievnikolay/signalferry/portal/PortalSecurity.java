package io.github.todosievnikolay.signalferry.portal;

import io.github.todosievnikolay.signalferry.account.DashboardProperties;
import io.github.todosievnikolay.signalferry.web.PageSecurity;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.Cookie;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.preauth.PreAuthenticatedAuthenticationToken;
import org.springframework.security.web.csrf.CsrfFilter;
import org.springframework.web.filter.OncePerRequestFilter;
import org.springframework.web.util.WebUtils;

/**
 * The portal has its own filter chain, which knows only the cookie of the portal. So a customer can never be taken for
 * a member of the team, and the other way round.
 */
@Configuration(proxyBeanMethods = false)
class PortalSecurity {

    static final String ENDED_PAGE = "/portal/ended";

    @Bean
    @Order(0)
    SecurityFilterChain portalChain(HttpSecurity http, PortalAccess access, DashboardProperties properties) throws Exception {
        return http
                .securityMatcher("/portal", "/portal/**")
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers(PortalAccess.OPEN_PATH + "*", ENDED_PAGE).permitAll()
                        .anyRequest().authenticated())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(basic -> basic.disable())
                .formLogin(form -> form.disable())
                .logout(logout -> logout.disable())
                .csrf(csrf -> csrf.csrfTokenRepository(
                        PageSecurity.csrfTokens("SF_PORTAL_CSRF", PortalCookie.PATH, properties.https())))
                // before the tokens of forms are checked, so that a wrong one can be told from a session that has ended
                .addFilterBefore(new SessionFilter(access), CsrfFilter.class)
                .exceptionHandling(handling -> handling
                        .authenticationEntryPoint((request, response, exception) -> response.sendRedirect(ENDED_PAGE))
                        .accessDeniedHandler((request, response, exception) -> {
                            if (SecurityContextHolder.getContext().getAuthentication() == null) {
                                response.sendRedirect(ENDED_PAGE);
                            } else {
                                response.sendError(HttpStatus.FORBIDDEN.value());
                            }
                        }))
                .headers(PageSecurity::headers)
                .build();
    }

    /** Not a bean, because Spring Boot would add it to the requests of the API as well. */
    private static final class SessionFilter extends OncePerRequestFilter {

        private final PortalAccess access;

        SessionFilter(PortalAccess access) {
            this.access = access;
        }

        @Override
        protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
                throws ServletException, IOException {
            Cookie cookie = WebUtils.getCookie(request, PortalCookie.NAME);
            if (cookie != null) {
                access.user(cookie.getValue()).ifPresent(user -> {
                    SecurityContext context = SecurityContextHolder.createEmptyContext();
                    context.setAuthentication(new PreAuthenticatedAuthenticationToken(user, "", List.of()));
                    SecurityContextHolder.setContext(context);
                });
            }
            chain.doFilter(request, response);
        }
    }
}
