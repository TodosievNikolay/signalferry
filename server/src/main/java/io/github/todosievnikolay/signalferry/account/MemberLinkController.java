package io.github.todosievnikolay.signalferry.account;

import io.github.todosievnikolay.signalferry.mail.Mails;
import io.github.todosievnikolay.signalferry.web.HtmlController;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.util.Map;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.core.task.TaskExecutor;
import org.springframework.http.HttpStatus;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/**
 * The pages behind links in emails, and the one that asks for such a link. Opening a link only shows a form: mail
 * scanners open them too.
 */
@HtmlController
class MemberLinkController {

    private static final Logger log = LoggerFactory.getLogger(MemberLinkController.class);
    private static final String ENDED = "redirect:/forgot-password?ended";

    private final PasswordResets resets;
    private final EmailConfirmations confirmations;
    private final Throttle throttle;
    private final Mails mails;
    private final TaskExecutor executor;

    MemberLinkController(PasswordResets resets, EmailConfirmations confirmations, Throttle throttle, Mails mails,
            @Qualifier("applicationTaskExecutor") TaskExecutor executor) {
        this.resets = resets;
        this.confirmations = confirmations;
        this.throttle = throttle;
        this.mails = mails;
        this.executor = executor;
    }

    @GetMapping("/forgot-password")
    String forgotPassword(Model model) {
        model.addAttribute("mail", mails.enabled());
        return "forgot-password";
    }

    /** Answers before it looks for the account: otherwise the time of the answer would tell whether there is one. */
    @PostMapping("/forgot-password")
    String forgotPassword(@RequestParam String email, HttpServletRequest request) {
        if (!throttle.allowForgotten(request.getRemoteAddr())) {
            return "redirect:/forgot-password?throttled";
        }
        executor.execute(() -> {
            try {
                resets.sendLink(email);
            } catch (RuntimeException e) {
                log.error("Could not create the email for a new password", e);
            }
        });
        return "redirect:/forgot-password?sent";
    }

    @GetMapping("/reset-password/{token}")
    String resetPassword(@PathVariable String token, Model model) {
        return resetForm(token, Map.of(), model);
    }

    @PostMapping("/reset-password/{token}")
    String resetPassword(@PathVariable String token, @RequestParam String password, Model model,
            HttpServletRequest request, HttpServletResponse response) {
        String problem = Passwords.problem(password).orElse(null);
        if (problem != null) {
            response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
            return resetForm(token, Map.of("password", problem), model);
        }
        String email = resets.open(token).orElse(null);
        if (email == null || !resets.reset(token, password)) {
            return ENDED;
        }
        // usually somebody who has just tried too many passwords
        throttle.signedIn(email, request.getRemoteAddr());
        return "redirect:/login?reset";
    }

    private String resetForm(String token, Map<String, String> errors, Model model) {
        String email = resets.open(token).orElse(null);
        if (email == null) {
            return ENDED;
        }
        model.addAttribute("email", email);
        model.addAttribute("token", token);
        model.addAttribute("errors", errors);
        return "reset-password";
    }

    @GetMapping("/confirm-email/{token}")
    String confirmEmail(@PathVariable String token, Model model) {
        model.addAttribute("email", confirmations.open(token));
        model.addAttribute("token", token);
        return "confirm-email";
    }

    @PostMapping("/confirm-email/{token}")
    String confirmEmail(@PathVariable String token) {
        confirmations.confirm(token);
        return "redirect:/login?confirmed";
    }
}
