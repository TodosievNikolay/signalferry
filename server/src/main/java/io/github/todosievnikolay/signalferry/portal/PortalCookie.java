package io.github.todosievnikolay.signalferry.portal;

import io.github.todosievnikolay.signalferry.account.DashboardProperties;
import java.time.Duration;
import org.springframework.http.ResponseCookie;
import org.springframework.stereotype.Component;

/** Not the cookie of the dashboard: a member of the team who opens a link must stay signed in there. */
@Component
class PortalCookie {

    static final String NAME = "SF_PORTAL";
    static final String PATH = "/portal";

    private final DashboardProperties properties;

    PortalCookie(DashboardProperties properties) {
        this.properties = properties;
    }

    /** It goes away with the browser window; the session behind it ends by itself anyway. */
    String with(String session) {
        return cookie(session).build().toString();
    }

    String removed() {
        return cookie("").maxAge(Duration.ZERO).build().toString();
    }

    private ResponseCookie.ResponseCookieBuilder cookie(String value) {
        // "Strict" would leave it out right after the link, because the click was on another website
        return ResponseCookie.from(NAME, value).path(PATH).httpOnly(true).sameSite("Lax").secure(properties.https());
    }
}
