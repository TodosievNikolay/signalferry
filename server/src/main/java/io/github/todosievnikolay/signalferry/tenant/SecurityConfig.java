package io.github.todosievnikolay.signalferry.tenant;

import io.github.todosievnikolay.signalferry.config.Hashing;
import io.github.todosievnikolay.signalferry.config.SignalFerryProperties;
import java.security.MessageDigest;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.userdetails.UserDetailsService;
import org.springframework.security.core.userdetails.UsernameNotFoundException;
import org.springframework.security.web.AuthenticationEntryPoint;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import org.springframework.security.web.authentication.preauth.PreAuthenticatedAuthenticationToken;

@Configuration(proxyBeanMethods = false)
class SecurityConfig {

    /** The operator of the installation: creates tenants and reads metrics. */
    @Bean
    @Order(1)
    SecurityFilterChain adminChain(HttpSecurity http, SignalFerryProperties properties) throws Exception {
        byte[] expected = Hashing.sha256(properties.adminToken());
        http.securityMatcher("/admin/**", "/actuator/**")
                .authorizeHttpRequests(requests -> requests
                        .requestMatchers("/actuator/health/**").permitAll()
                        .anyRequest().authenticated());
        // hashes have equal length and are compared in constant time, so the answer time reveals nothing
        return stateless(http, token -> MessageDigest.isEqual(expected, Hashing.sha256(token))
                ? Optional.of(authenticated("admin")) : Optional.empty());
    }

    @Bean
    @Order(2)
    SecurityFilterChain apiChain(HttpSecurity http, TenantService tenants) throws Exception {
        http.authorizeHttpRequests(requests -> requests
                .requestMatchers("/docs/**", "/swagger-ui/**", "/v3/api-docs/**", "/error").permitAll()
                .anyRequest().authenticated());
        return stateless(http, token -> tenants.authenticate(token).map(SecurityConfig::authenticated));
    }

    /** There are no users with passwords; this also stops Spring Boot from inventing a default one. */
    @Bean
    UserDetailsService noUsers() {
        return username -> {
            throw new UsernameNotFoundException("password login is not supported");
        };
    }

    private static SecurityFilterChain stateless(HttpSecurity http,
            Function<String, Optional<Authentication>> authenticator) throws Exception {
        return http
                // no cookies and no sessions, so there is nothing a forged cross-site request could use
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(basic -> basic.disable())
                .formLogin(form -> form.disable())
                .logout(logout -> logout.disable())
                .exceptionHandling(handling -> handling.authenticationEntryPoint(unauthorized()))
                .addFilterBefore(new BearerTokenFilter(authenticator), UsernamePasswordAuthenticationFilter.class)
                .build();
    }

    private static Authentication authenticated(Object principal) {
        return new PreAuthenticatedAuthenticationToken(principal, "", List.of());
    }

    private static AuthenticationEntryPoint unauthorized() {
        return (request, response, exception) -> {
            response.setStatus(HttpStatus.UNAUTHORIZED.value());
            response.setHeader(HttpHeaders.WWW_AUTHENTICATE, "Bearer");
            response.setContentType(MediaType.APPLICATION_PROBLEM_JSON_VALUE);
            response.getWriter().write("""
                    {"title":"Unauthorized","status":401,"detail":"a valid bearer token is required"}""");
        };
    }
}
