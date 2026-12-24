package io.github.todosievnikolay.signalferry.demo;

import io.github.todosievnikolay.signalferry.account.DashboardProperties;
import io.github.todosievnikolay.signalferry.account.Member;
import io.github.todosievnikolay.signalferry.web.ConflictException;
import io.github.todosievnikolay.signalferry.web.HtmlController;
import io.github.todosievnikolay.signalferry.web.MonthlyLimitException;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import io.github.todosievnikolay.signalferry.web.TooManyRequestsException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.UUID;
import java.util.function.Supplier;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpHeaders;
import org.springframework.http.ResponseCookie;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.CookieValue;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** The page that everybody can see. An installation without the demo has no use for it and starts with the dashboard. */
@HtmlController
class DemoController {

    static final String SEND = "/demo/send";
    static final String SWITCH = "/demo/switch";
    static final String RETRY = "/demo/retry";
    private static final String COOKIE = "SF_DEMO";

    private final DemoService demo;
    private final DemoProperties properties;
    private final DashboardProperties dashboard;

    DemoController(DemoService demo, DemoProperties properties, DashboardProperties dashboard) {
        this.demo = demo;
        this.properties = properties;
        this.dashboard = dashboard;
    }

    @GetMapping("/")
    String start(@AuthenticationPrincipal @Nullable Member member,
            @CookieValue(name = COOKIE, required = false) @Nullable String token, Model model) {
        if (!properties.enabled()) {
            return "redirect:/app";
        }
        model.addAttribute("member", member);
        model.addAttribute("signup", dashboard.signup());
        model.addAttribute("publicUrl", dashboard.link(""));
        model.addAttribute("demo", demo.show(token));
        return "welcome";
    }

    @PostMapping(SEND)
    String send(@CookieValue(name = COOKIE, required = false) @Nullable String token, HttpServletRequest request,
            HttpServletResponse response) {
        return act(response, () -> demo.send(token, request.getRemoteAddr()));
    }

    @PostMapping(SWITCH)
    String switchReceiver(@CookieValue(name = COOKIE, required = false) @Nullable String token, @RequestParam boolean down,
            HttpServletRequest request, HttpServletResponse response) {
        return act(response, () -> demo.switchReceiver(token, request.getRemoteAddr(), down));
    }

    @PostMapping(RETRY)
    String retry(@CookieValue(name = COOKIE, required = false) @Nullable String token, @RequestParam UUID delivery,
            HttpServletRequest request, HttpServletResponse response) {
        return act(response, () -> {
            demo.sendNow(token, request.getRemoteAddr(), delivery);
            return token;
        });
    }

    private String act(HttpServletResponse response, Supplier<String> action) {
        if (!properties.enabled()) {
            throw new NotFoundException("page");
        }
        try {
            String token = action.get();
            response.addHeader(HttpHeaders.SET_COOKIE, ResponseCookie.from(COOKIE, token).path("/").httpOnly(true)
                    .sameSite("Lax").secure(dashboard.https()).maxAge(DemoService.KEPT).build().toString());
            return "redirect:/#try";
        } catch (TooManyRequestsException | MonthlyLimitException e) {
            return "redirect:/?busy#try";
        } catch (ConflictException | NotFoundException e) {
            // the attempt that the visitor wants is running already, or the visit has ended
            return "redirect:/#try";
        }
    }
}
