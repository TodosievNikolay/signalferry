package io.github.todosievnikolay.signalferry.account;

import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.List;
import org.springframework.http.HttpMethod;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.web.authentication.AuthenticationSuccessHandler;
import org.springframework.security.web.authentication.SavedRequestAwareAuthenticationSuccessHandler;
import org.springframework.security.web.context.HttpSessionSecurityContextRepository;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.savedrequest.CookieRequestCache;
import org.springframework.security.web.savedrequest.RequestCache;
import org.springframework.security.web.servlet.util.matcher.PathPatternRequestMatcher;
import org.springframework.stereotype.Component;

/** What comes after the right password: the page for the code if there is a second factor, otherwise the dashboard. */
@Component
class SignIn implements AuthenticationSuccessHandler {

    static final String CODE_PAGE = "/login/code";

    private final CookieRequestCache requestCache = new CookieRequestCache();
    private final SavedRequestAwareAuthenticationSuccessHandler dashboard = new SavedRequestAwareAuthenticationSuccessHandler();
    private final SecurityContextRepository contexts = new HttpSessionSecurityContextRepository();

    SignIn(DashboardProperties properties) {
        requestCache.setRequestMatcher(PathPatternRequestMatcher.withDefaults().matcher(HttpMethod.GET, "/app/**"));
        requestCache.setCookieCustomizer(cookie -> {
            cookie.setAttribute("SameSite", "Lax");
            cookie.setSecure(properties.https());
        });
        dashboard.setRequestCache(requestCache);
        dashboard.setDefaultTargetUrl("/app");
    }

    /** Brings people back to the page they wanted before they had to sign in. */
    RequestCache requestCache() {
        return requestCache;
    }

    @Override
    public void onAuthenticationSuccess(HttpServletRequest request, HttpServletResponse response,
            Authentication authentication) throws IOException, ServletException {
        if (authentication.getPrincipal() instanceof HalfSignedIn) {
            response.sendRedirect(CODE_PAGE);
        } else {
            dashboard.onAuthenticationSuccess(request, response, authentication);
        }
    }

    /** The second half, after the right code. The session gets a new id, as after the password. */
    void complete(HttpServletRequest request, HttpServletResponse response, HalfSignedIn half)
            throws IOException, ServletException {
        request.changeSessionId();
        Authentication authentication = UsernamePasswordAuthenticationToken.authenticated(half.member(), null, List.of());
        SecurityContext context = SecurityContextHolder.createEmptyContext();
        context.setAuthentication(authentication);
        SecurityContextHolder.setContext(context);
        contexts.saveContext(context, request, response);
        dashboard.onAuthenticationSuccess(request, response, authentication);
    }
}
