package io.github.todosievnikolay.signalferry.dashboard;

import io.github.todosievnikolay.signalferry.account.AccountService;
import io.github.todosievnikolay.signalferry.account.EmailConfirmations;
import io.github.todosievnikolay.signalferry.account.Emails;
import io.github.todosievnikolay.signalferry.account.InvitationService;
import io.github.todosievnikolay.signalferry.account.Member;
import io.github.todosievnikolay.signalferry.endpoint.EndpointService;
import io.github.todosievnikolay.signalferry.mail.Mails;
import io.github.todosievnikolay.signalferry.tenant.LimitService;
import io.github.todosievnikolay.signalferry.tenant.TenantService;
import io.github.todosievnikolay.signalferry.web.ConflictException;
import io.github.todosievnikolay.signalferry.web.HtmlController;
import io.github.todosievnikolay.signalferry.web.InvalidRequestException;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

/** API keys, team and the own account. */
@HtmlController
class SettingsPages {

    private static final int MAX_NAME = 200;

    private final TenantService tenants;
    private final AccountService accounts;
    private final InvitationService invitations;
    private final LimitService limits;
    private final EndpointService endpoints;
    private final EmailConfirmations confirmations;
    private final Mails mails;

    SettingsPages(TenantService tenants, AccountService accounts, InvitationService invitations, LimitService limits,
            EndpointService endpoints, EmailConfirmations confirmations, Mails mails) {
        this.tenants = tenants;
        this.accounts = accounts;
        this.invitations = invitations;
        this.limits = limits;
        this.endpoints = endpoints;
        this.confirmations = confirmations;
        this.mails = mails;
    }

    @GetMapping("/app/keys")
    String keys(@AuthenticationPrincipal Member member, Model model) {
        model.addAttribute("keys", tenants.listKeys(member.tenantId()));
        model.addAttribute("limits", limits.of(member.tenantId()));
        model.addAttribute("endpoints", endpoints.count(member.tenantId()));
        return "keys";
    }

    /** No redirect, for the same reason as with signing secrets: the key is shown once and stored nowhere. */
    @PostMapping("/app/keys")
    String createKey(@AuthenticationPrincipal Member member, @RequestParam String name, Model model) {
        String text = name.replace("\0", "").strip();
        text = text.isEmpty() ? "unnamed" : text.substring(0, Math.min(text.length(), MAX_NAME));
        model.addAttribute("created", tenants.createKey(member.tenantId(), text));
        return keys(member, model);
    }

    @PostMapping("/app/keys/{id}/revoke")
    String revokeKey(@AuthenticationPrincipal Member member, @PathVariable UUID id, RedirectAttributes redirect) {
        tenants.revokeKey(member.tenantId(), id);
        redirect.addFlashAttribute("notice", "Key revoked. It stopped working at once.");
        return "redirect:/app/keys";
    }

    @GetMapping("/app/team")
    String team(@AuthenticationPrincipal Member member, Model model) {
        return team(member, "", Map.of(), model);
    }

    @PostMapping("/app/team/invitations")
    String invite(@AuthenticationPrincipal Member member, @RequestParam String email, Model model,
            HttpServletResponse response, RedirectAttributes redirect) {
        String error = "This is not an email address.";
        if (Emails.looksValid(email)) {
            try {
                if (mails.enabled()) {
                    invitations.inviteByEmail(member, email);
                    redirect.addFlashAttribute("notice", "Invitation sent to " + email.strip() + ".");
                    return "redirect:/app/team";
                }
                model.addAttribute("created", invitations.invite(member.tenantId(), email));
                return team(member, "", Map.of(), model);
            } catch (ConflictException e) {
                error = e.getMessage();
            }
        }
        response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
        return team(member, email, Map.of("email", error), model);
    }

    @PostMapping("/app/team/invitations/{id}/withdraw")
    String withdraw(@AuthenticationPrincipal Member member, @PathVariable UUID id, RedirectAttributes redirect) {
        invitations.withdraw(member.tenantId(), id);
        redirect.addFlashAttribute("notice", "Invitation withdrawn. The link does not work any more.");
        return "redirect:/app/team";
    }

    @PostMapping("/app/team/{id}/remove")
    String remove(@AuthenticationPrincipal Member member, @PathVariable UUID id, RedirectAttributes redirect) {
        accounts.remove(member, id);
        redirect.addFlashAttribute("notice", "Member removed and signed out everywhere.");
        return "redirect:/app/team";
    }

    @GetMapping("/app/account")
    String account(@AuthenticationPrincipal Member member, Model model) {
        return account(member, Map.of(), model);
    }

    @PostMapping("/app/account/confirmation")
    String confirmEmail(@AuthenticationPrincipal Member member, RedirectAttributes redirect) {
        if (confirmations.request(member)) {
            redirect.addFlashAttribute("notice", "Sent. Open the link in the email to confirm your address.");
        } else {
            redirect.addFlashAttribute("problem", "There were several emails to this address already. Try again in an hour.");
        }
        return "redirect:/app/account";
    }

    @PostMapping("/app/account/warnings")
    String warnings(@AuthenticationPrincipal Member member, @RequestParam(defaultValue = "false") boolean wanted,
            RedirectAttributes redirect) {
        accounts.setWantsWarnings(member, wanted);
        redirect.addFlashAttribute("notice", wanted ? "You get emails about endpoints with problems."
                : "You get no more emails about endpoints.");
        return "redirect:/app/account";
    }

    @PostMapping("/app/account/password")
    String changePassword(@AuthenticationPrincipal Member member, @RequestParam String current,
            @RequestParam String next, HttpSession session, Model model, HttpServletResponse response,
            RedirectAttributes redirect) {
        try {
            accounts.changePassword(member, current, next, session.getId());
        } catch (InvalidRequestException e) {
            response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
            return account(member, Map.of("password", e.getMessage()), model);
        }
        redirect.addFlashAttribute("notice", "Password changed. All other sessions of yours have ended.");
        return "redirect:/app/account";
    }

    private String account(Member member, Map<String, String> errors, Model model) {
        model.addAttribute("mail", mails.enabled());
        model.addAttribute("unconfirmed", confirmations.isMissing(member));
        model.addAttribute("wantsWarnings", accounts.wantsWarnings(member));
        model.addAttribute("errors", errors);
        return "account";
    }

    private String team(Member member, String email, Map<String, String> errors, Model model) {
        model.addAttribute("members", accounts.list(member.tenantId()));
        model.addAttribute("invitations", invitations.list(member.tenantId()));
        model.addAttribute("email", email);
        model.addAttribute("mail", mails.enabled());
        model.addAttribute("errors", errors);
        return "team";
    }
}
