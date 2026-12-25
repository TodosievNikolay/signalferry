package io.github.todosievnikolay.signalferry.dashboard;

import io.github.todosievnikolay.signalferry.account.AccountService;
import io.github.todosievnikolay.signalferry.account.EmailConfirmations;
import io.github.todosievnikolay.signalferry.account.Emails;
import io.github.todosievnikolay.signalferry.account.InvitationService;
import io.github.todosievnikolay.signalferry.account.Member;
import io.github.todosievnikolay.signalferry.account.Role;
import io.github.todosievnikolay.signalferry.account.SecondFactors;
import io.github.todosievnikolay.signalferry.mail.Mails;
import io.github.todosievnikolay.signalferry.tenant.KeyRight;
import io.github.todosievnikolay.signalferry.tenant.TenantService;
import io.github.todosievnikolay.signalferry.web.ConflictException;
import io.github.todosievnikolay.signalferry.web.HtmlController;
import io.github.todosievnikolay.signalferry.web.InvalidRequestException;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.util.List;
import java.util.Map;
import java.util.Set;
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
    private final EmailConfirmations confirmations;
    private final SecondFactors secondFactors;
    private final Mails mails;

    SettingsPages(TenantService tenants, AccountService accounts, InvitationService invitations,
            EmailConfirmations confirmations, SecondFactors secondFactors, Mails mails) {
        this.tenants = tenants;
        this.accounts = accounts;
        this.invitations = invitations;
        this.confirmations = confirmations;
        this.secondFactors = secondFactors;
        this.mails = mails;
    }

    /**
     * The form for a new key.
     *
     * @param everything the other choice is a list of rights
     */
    public record KeyForm(String name, boolean everything, Set<KeyRight> rights) {

        /** Most applications need no more, and the harmless choice should be the one that needs no thinking. */
        static final KeyForm EMPTY = new KeyForm("", false, Set.of(KeyRight.SEND));
    }

    @GetMapping("/app/keys")
    String keys(@AuthenticationPrincipal Member member, Model model) {
        return keys(member, KeyForm.EMPTY, Map.of(), model);
    }

    private String keys(Member member, KeyForm form, Map<String, String> errors, Model model) {
        model.addAttribute("keys", tenants.listKeys(member.tenantId()));
        model.addAttribute("rights", KeyRight.values());
        model.addAttribute("form", form);
        model.addAttribute("errors", errors);
        return "keys";
    }

    /** No redirect, for the same reason as with signing secrets: the key is shown once and stored nowhere. */
    @PostMapping("/app/keys")
    @RequiresRole(Role.OWNER)
    String createKey(@AuthenticationPrincipal Member member, @RequestParam String name,
            @RequestParam(defaultValue = "some") String access, @RequestParam(defaultValue = "") Set<KeyRight> rights,
            Model model, HttpServletResponse response) {
        String text = name.replace("\0", "").strip();
        text = text.isEmpty() ? "unnamed" : text.substring(0, Math.min(text.length(), MAX_NAME));
        boolean everything = access.equals("every");
        if (!everything && rights.isEmpty()) {
            response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
            return keys(member, new KeyForm(name, false, rights), Map.of("rights", "Choose at least one."), model);
        }
        model.addAttribute("created", tenants.createKey(member.tenantId(), text, everything ? null : rights));
        return keys(member, model);
    }

    @PostMapping("/app/keys/{id}/revoke")
    @RequiresRole(Role.OWNER)
    String revokeKey(@AuthenticationPrincipal Member member, @PathVariable UUID id, RedirectAttributes redirect) {
        tenants.revokeKey(member.tenantId(), id);
        redirect.addFlashAttribute("notice", "Key revoked. It stopped working at once.");
        return "redirect:/app/keys";
    }

    @GetMapping("/app/team")
    String team(@AuthenticationPrincipal Member member, Model model) {
        return team(member, "", Role.EDITOR, Map.of(), model);
    }

    @PostMapping("/app/team/invitations")
    @RequiresRole(Role.OWNER)
    String invite(@AuthenticationPrincipal Member member, @RequestParam String email, @RequestParam Role role, Model model,
            HttpServletResponse response, RedirectAttributes redirect) {
        String error = "This is not an email address.";
        if (Emails.looksValid(email)) {
            try {
                if (mails.enabled()) {
                    invitations.inviteByEmail(member, email, role);
                    redirect.addFlashAttribute("notice", "Invitation sent to " + email.strip() + ".");
                    return "redirect:/app/team";
                }
                model.addAttribute("created", invitations.invite(member.tenantId(), email, role));
                return team(member, "", Role.EDITOR, Map.of(), model);
            } catch (ConflictException e) {
                error = e.getMessage();
            }
        }
        response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
        return team(member, email, role, Map.of("email", error), model);
    }

    @PostMapping("/app/team/invitations/{id}/withdraw")
    @RequiresRole(Role.OWNER)
    String withdraw(@AuthenticationPrincipal Member member, @PathVariable UUID id, RedirectAttributes redirect) {
        invitations.withdraw(member.tenantId(), id);
        redirect.addFlashAttribute("notice", "Invitation withdrawn. The link does not work any more.");
        return "redirect:/app/team";
    }

    @PostMapping("/app/team/{id}/role")
    @RequiresRole(Role.OWNER)
    String changeRole(@AuthenticationPrincipal Member member, @PathVariable UUID id, @RequestParam Role role,
            RedirectAttributes redirect) {
        accounts.changeRole(member, id, role);
        redirect.addFlashAttribute("notice", "Role changed. It counts from now on.");
        return "redirect:/app/team";
    }

    @PostMapping("/app/team/{id}/remove")
    @RequiresRole(Role.OWNER)
    String remove(@AuthenticationPrincipal Member member, @PathVariable UUID id, RedirectAttributes redirect) {
        accounts.remove(member, id);
        redirect.addFlashAttribute("notice", "Member removed and signed out everywhere.");
        return "redirect:/app/team";
    }

    @PostMapping("/app/team/second-factor/require")
    @RequiresRole(Role.OWNER)
    String requireSecondFactor(@AuthenticationPrincipal Member member, RedirectAttributes redirect) {
        secondFactors.require(member);
        redirect.addFlashAttribute("notice", "From now on, everybody in this team needs a second factor.");
        return "redirect:/app/team";
    }

    @PostMapping("/app/team/second-factor/stop-requiring")
    @RequiresRole(Role.OWNER)
    String stopRequiringSecondFactor(@AuthenticationPrincipal Member member, @RequestParam String code, Model model,
            HttpServletResponse response, RedirectAttributes redirect) {
        SecondFactors.Check check = secondFactors.stopRequiring(member, code);
        if (check != SecondFactors.Check.RIGHT) {
            response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
            return team(member, "", Role.EDITOR, Map.of("code", check.problem()), model);
        }
        redirect.addFlashAttribute("notice", "Nobody has to have a second factor any more. Those that are on stay on.");
        return "redirect:/app/team";
    }

    @GetMapping("/app/account")
    String account(@AuthenticationPrincipal Member member, Model model) {
        return account(member, Map.of(), model);
    }

    @PostMapping("/app/account/confirmation")
    @RequiresRole(Role.VIEWER)
    String confirmEmail(@AuthenticationPrincipal Member member, RedirectAttributes redirect) {
        if (confirmations.request(member)) {
            redirect.addFlashAttribute("notice", "Sent. Open the link in the email to confirm your address.");
        } else {
            redirect.addFlashAttribute("problem", "There were several emails to this address already. Try again in an hour.");
        }
        return "redirect:/app/account";
    }

    @PostMapping("/app/account/warnings")
    @RequiresRole(Role.VIEWER)
    String warnings(@AuthenticationPrincipal Member member, @RequestParam(defaultValue = "false") boolean wanted,
            RedirectAttributes redirect) {
        accounts.setWantsWarnings(member, wanted);
        redirect.addFlashAttribute("notice", wanted ? "You get emails about endpoints with problems."
                : "You get no more emails about endpoints.");
        return "redirect:/app/account";
    }

    @PostMapping("/app/account/password")
    @RequiresRole(Role.VIEWER)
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
        model.addAttribute("secondFactor", secondFactors.isActive(member.id()));
        model.addAttribute("wantsWarnings", accounts.wantsWarnings(member));
        model.addAttribute("errors", errors);
        return "account";
    }

    private String team(Member member, String email, Role newRole, Map<String, String> errors, Model model) {
        List<AccountService.Listed> members = accounts.list(member.tenantId());
        model.addAttribute("members", members);
        model.addAttribute("withoutSecondFactor", members.stream().filter(it -> !it.secondFactor()).count());
        model.addAttribute("ownSecondFactor", members.stream().anyMatch(it -> it.id().equals(member.id()) && it.secondFactor()));
        model.addAttribute("invitations", invitations.list(member.tenantId()));
        model.addAttribute("email", email);
        model.addAttribute("newRole", newRole);
        model.addAttribute("roles", Role.values());
        model.addAttribute("mail", mails.enabled());
        model.addAttribute("errors", errors);
        return "team";
    }
}
