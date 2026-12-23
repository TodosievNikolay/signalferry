package io.github.todosievnikolay.signalferry.account;

import io.github.todosievnikolay.signalferry.web.HtmlController;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** The page between the password and the dashboard. */
@HtmlController
class SignInCodeController {

    private final SecondFactors secondFactors;
    private final SignIn signIn;

    SignInCodeController(SecondFactors secondFactors, SignIn signIn) {
        this.secondFactors = secondFactors;
        this.signIn = signIn;
    }

    /** Members who are signed in already go on from the login page to the dashboard. */
    @GetMapping(SignIn.CODE_PAGE)
    String code(@AuthenticationPrincipal @Nullable HalfSignedIn half) {
        return half == null ? "redirect:/login" : "login-code";
    }

    /** @return nothing if the code is right, because the answer is complete then */
    @PostMapping(SignIn.CODE_PAGE)
    @Nullable String code(@AuthenticationPrincipal @Nullable HalfSignedIn half, @RequestParam String code, Model model,
            HttpServletRequest request, HttpServletResponse response) throws ServletException, IOException {
        if (half == null) {
            return "redirect:/login";
        }
        // the second factor can have been turned off or reset in the meantime
        if (half.hasEnded() || !secondFactors.isActive(half.member().id())) {
            request.logout();
            return "redirect:/login?expired";
        }
        SecondFactors.Check check = secondFactors.check(half.member().id(), code);
        if (check == SecondFactors.Check.RIGHT) {
            signIn.complete(request, response, half);
            return null;
        }
        response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
        model.addAttribute("error", check.problem());
        return "login-code";
    }
}
