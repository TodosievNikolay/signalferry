package io.github.todosievnikolay.signalferry.portal;

import io.github.todosievnikolay.signalferry.web.HtmlController;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Optional;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;

/** The way into the portal and out of it. The pages in between are in the package "dashboard". */
@HtmlController
class PortalDoor {

    private final PortalAccess access;
    private final PortalCookie cookie;

    PortalDoor(PortalAccess access, PortalCookie cookie) {
        this.access = access;
        this.cookie = cookie;
    }

    @GetMapping(PortalAccess.OPEN_PATH + "{token}")
    String open(@PathVariable String token, HttpServletResponse response) {
        Optional<String> session = access.enter(token);
        session.ifPresent(value -> response.addHeader(HttpHeaders.SET_COOKIE, cookie.with(value)));
        return session.isPresent() ? "redirect:/portal" : "redirect:" + PortalSecurity.ENDED_PAGE;
    }

    @PostMapping("/portal/leave")
    String leave(@CookieValue(PortalCookie.NAME) @Nullable String session, HttpServletResponse response) {
        if (session != null) {
            access.leave(session);
        }
        response.addHeader(HttpHeaders.SET_COOKIE, cookie.removed());
        return "redirect:" + PortalSecurity.ENDED_PAGE + "?left";
    }

    @GetMapping(PortalSecurity.ENDED_PAGE)
    @ResponseStatus(HttpStatus.GONE)
    String ended(@RequestParam(required = false) @Nullable String left, Model model) {
        model.addAttribute("left", left != null);
        return "portal-ended";
    }
}
