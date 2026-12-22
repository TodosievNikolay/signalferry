package io.github.todosievnikolay.signalferry.account;

import io.github.todosievnikolay.signalferry.web.ConflictException;
import io.github.todosievnikolay.signalferry.web.HtmlController;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.HashMap;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.ui.Model;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;

/** The pages for people who are not signed in yet. */
@HtmlController
class AccountController {

    private static final String HOME = "redirect:/app";

    private final AccountService accounts;
    private final InvitationService invitations;
    private final Throttle throttle;
    private final DashboardProperties properties;

    AccountController(AccountService accounts, InvitationService invitations, Throttle throttle,
            DashboardProperties properties) {
        this.accounts = accounts;
        this.invitations = invitations;
        this.throttle = throttle;
        this.properties = properties;
    }

    record SignUpForm(
            @NotBlank(message = "Enter the name of your company or project.") @Size(max = 200)
            @Pattern(regexp = "[^\\x00]*") @Nullable String company,
            @NotBlank(message = "Enter your email address.") @Email(message = "This is not an email address.")
            @Size(max = Emails.MAX_LENGTH) @Pattern(regexp = "[^\\x00]*") @Nullable String email,
            @Nullable String password) {
    }

    @GetMapping("/")
    String home() {
        return HOME;
    }

    @GetMapping("/login")
    String login(@AuthenticationPrincipal @Nullable Member member, Model model) {
        model.addAttribute("signup", properties.signup());
        return member == null ? "login" : HOME;
    }

    @GetMapping("/signup")
    String signUp(@AuthenticationPrincipal @Nullable Member member, Model model) {
        requireSignUp();
        model.addAttribute("form", new SignUpForm(null, null, null));
        model.addAttribute("errors", Map.of());
        return member == null ? "signup" : HOME;
    }

    @PostMapping("/signup")
    String signUp(@AuthenticationPrincipal @Nullable Member member, @Valid @ModelAttribute("form") SignUpForm form,
            BindingResult binding, Model model, HttpServletRequest request, HttpServletResponse response) {
        requireSignUp();
        if (member != null) {
            return HOME;
        }
        Map<String, String> errors = errors(binding);
        Passwords.problem(form.password()).ifPresent(problem -> errors.put("password", problem));
        if (errors.isEmpty() && !throttle.allowSignUp(request.getRemoteAddr())) {
            errors.put("form", "Too many new accounts from your network. Try again in 15 minutes.");
        }
        if (errors.isEmpty()) {
            try {
                Member created = accounts.signUp(form.company().strip(), form.email(), form.password());
                return signIn(request, created, form.password());
            } catch (ConflictException e) {
                errors.put("email", e.getMessage());
            }
        }
        response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
        model.addAttribute("errors", errors);
        return "signup";
    }

    @GetMapping("/join/{token}")
    String join(@AuthenticationPrincipal @Nullable Member member, @PathVariable String token, Model model) {
        model.addAttribute("invitation", invitations.open(token));
        model.addAttribute("token", token);
        model.addAttribute("member", member);
        model.addAttribute("errors", Map.of());
        return "join";
    }

    @PostMapping("/join/{token}")
    String join(@AuthenticationPrincipal @Nullable Member member, @PathVariable String token,
            @RequestParam String password, Model model, HttpServletRequest request, HttpServletResponse response) {
        if (member != null) {
            return "redirect:/join/{token}";
        }
        String problem = Passwords.problem(password).orElse(null);
        if (problem == null) {
            Member created = invitations.accept(token, password);
            return signIn(request, created, password);
        }
        response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
        model.addAttribute("invitation", invitations.open(token));
        model.addAttribute("token", token);
        model.addAttribute("errors", Map.of("password", problem));
        return "join";
    }

    private static String signIn(HttpServletRequest request, Member member, String password) {
        try {
            request.login(member.email(), password);
            return HOME;
        } catch (ServletException e) {
            // the account exists, only this step failed, for example because of the limit for tries
            return "redirect:/login";
        }
    }

    private void requireSignUp() {
        if (!properties.signup()) {
            throw new NotFoundException("page");
        }
    }

    private static Map<String, String> errors(BindingResult binding) {
        Map<String, String> errors = new HashMap<>();
        binding.getFieldErrors().forEach(error -> errors.putIfAbsent(error.getField(), error.getDefaultMessage()));
        return errors;
    }
}
