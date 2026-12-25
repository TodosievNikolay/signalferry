package io.github.todosievnikolay.signalferry.dashboard;

import io.github.todosievnikolay.signalferry.account.Member;
import io.github.todosievnikolay.signalferry.account.Role;
import io.github.todosievnikolay.signalferry.account.SecondFactors;
import io.github.todosievnikolay.signalferry.web.HtmlController;
import io.github.todosievnikolay.signalferry.web.InvalidRequestException;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.util.List;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/**
 * Turning the second factor on and off. Secrets and recovery codes are part of the answer to a form, not of a page
 * after a redirect, for the same reason as signing secrets.
 */
@HtmlController
@RequestMapping("/app/account/second-factor")
class SecondFactorPages {

    private final SecondFactors secondFactors;

    SecondFactorPages(SecondFactors secondFactors) {
        this.secondFactors = secondFactors;
    }

    @GetMapping
    @OpenWithoutSecondFactor
    String show(@AuthenticationPrincipal Member member, Model model) {
        return page(member, Map.of(), model);
    }

    @PostMapping("/start")
    @OpenWithoutSecondFactor
    @RequiresRole(Role.VIEWER)
    String start(@AuthenticationPrincipal Member member, @RequestParam String password, Model model,
            HttpServletResponse response) {
        try {
            model.addAttribute("setup", secondFactors.start(member, password));
            return setup(null, model);
        } catch (InvalidRequestException e) {
            return page(member, problem("password", e.getMessage(), response), model);
        }
    }

    /** After a wrong code the secret is not shown again: it is in the app already, and nobody else should see it. */
    @PostMapping("/confirm")
    @OpenWithoutSecondFactor
    @RequiresRole(Role.VIEWER)
    String confirm(@AuthenticationPrincipal Member member, @RequestParam String code, HttpSession session, Model model,
            HttpServletResponse response) {
        List<String> codes = secondFactors.confirm(member, code, session.getId()).orElse(null);
        if (codes == null) {
            response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
            return setup(SecondFactors.Check.WRONG.problem(), model);
        }
        return recoveryCodes(codes, "The second factor is on", model);
    }

    @PostMapping("/recovery-codes")
    @RequiresRole(Role.VIEWER)
    String renew(@AuthenticationPrincipal Member member, @RequestParam String code, Model model,
            HttpServletResponse response) {
        SecondFactors.Renewed renewed = secondFactors.renewRecoveryCodes(member, code);
        return renewed.check() == SecondFactors.Check.RIGHT ? recoveryCodes(renewed.codes(), "New recovery codes", model)
                : page(member, problem("renew", renewed.check().problem(), response), model);
    }

    @PostMapping("/off")
    @RequiresRole(Role.VIEWER)
    String turnOff(@AuthenticationPrincipal Member member, @RequestParam String code, Model model,
            HttpServletResponse response, RedirectAttributes redirect) {
        SecondFactors.Check check = secondFactors.turnOff(member, code);
        if (check != SecondFactors.Check.RIGHT) {
            return page(member, problem("off", check.problem(), response), model);
        }
        // that is how people move to a new phone, so it is allowed even if the team requires one: nothing else opens before
        boolean required = Boolean.TRUE.equals(model.getAttribute("secondFactorRequired"));
        redirect.addFlashAttribute("notice", required ? "The old phone does not count any more. Now set up the new one."
                : "The second factor is off. Signing in needs only the password.");
        return required ? "redirect:/app/account/second-factor" : "redirect:/app/account";
    }

    private String page(Member member, Map<String, String> errors, Model model) {
        model.addAttribute("active", secondFactors.isActive(member.id()));
        model.addAttribute("codesLeft", secondFactors.recoveryCodesLeft(member.id()));
        model.addAttribute("errors", errors);
        return "second-factor";
    }

    private static String setup(@Nullable String error, Model model) {
        model.addAttribute("error", error);
        return "second-factor-setup";
    }

    private static String recoveryCodes(List<String> codes, String heading, Model model) {
        model.addAttribute("heading", heading);
        model.addAttribute("codes", String.join("\n", codes));
        return "recovery-codes";
    }

    private static Map<String, String> problem(String field, String text, HttpServletResponse response) {
        response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
        return Map.of(field, text);
    }
}
