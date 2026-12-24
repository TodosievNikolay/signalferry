package io.github.todosievnikolay.signalferry.demo;

import io.github.todosievnikolay.signalferry.account.DashboardProperties;
import io.github.todosievnikolay.signalferry.web.PageSecurity;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;

/** Open for everybody, and without a session: visitors have only the cookie of {@link DemoController}. */
@Configuration(proxyBeanMethods = false)
class DemoSecurity {

    /** Webhooks come from a server and have a signature, not a cookie with the token of a form. */
    @Bean
    @Order(0)
    SecurityFilterChain demoReceiverChain(HttpSecurity http) throws Exception {
        return open(http.securityMatcher(DemoReceiver.PATH + "*").csrf(csrf -> csrf.disable()));
    }

    @Bean
    @Order(0)
    SecurityFilterChain demoChain(HttpSecurity http, DashboardProperties properties) throws Exception {
        return open(http.securityMatcher(DemoController.SEND, DemoController.SWITCH, DemoController.RETRY)
                // the same cookie as on the start page, which has the forms
                .csrf(csrf -> csrf.csrfTokenRepository(PageSecurity.csrfTokens("SF_CSRF", "/", properties.https())))
                // for example because the browser keeps no cookies
                .exceptionHandling(handling -> handling.accessDeniedHandler(
                        (request, response, exception) -> response.sendRedirect("/?cookies#try")))
                .headers(PageSecurity::headers));
    }

    private static SecurityFilterChain open(HttpSecurity http) throws Exception {
        return http
                .authorizeHttpRequests(requests -> requests.anyRequest().permitAll())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .httpBasic(basic -> basic.disable())
                .formLogin(form -> form.disable())
                .logout(logout -> logout.disable())
                .build();
    }
}
