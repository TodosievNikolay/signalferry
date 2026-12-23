package io.github.todosievnikolay.signalferry.account;

import io.github.todosievnikolay.signalferry.tenant.TenantService;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** Links into the dashboard that the operator passes on by hand. */
@RestController
@Tag(name = "Tenants and API keys")
class AccountAdminController {

    private final InvitationService invitations;
    private final PasswordResets resets;
    private final SecondFactors secondFactors;
    private final TenantService tenants;

    AccountAdminController(InvitationService invitations, PasswordResets resets, SecondFactors secondFactors,
            TenantService tenants) {
        this.invitations = invitations;
        this.resets = resets;
        this.secondFactors = secondFactors;
        this.tenants = tenants;
    }

    record EmailRequest(
            @NotBlank @Email @Size(max = Emails.MAX_LENGTH) @Pattern(regexp = "[^\\x00]*") String email) {
    }

    /**
     * How the first person gets into the dashboard when sign-up is switched off, or a new owner when the only one is
     * gone. The answer contains a link that is valid for seven days. Give it to this person only: whoever has it joins
     * as an owner.
     */
    @PostMapping("/admin/tenants/{id}/invitations")
    @ResponseStatus(HttpStatus.CREATED)
    InvitationService.NewInvitation invite(@PathVariable UUID id, @Valid @RequestBody EmailRequest request) {
        tenants.name(id);
        return invitations.invite(id, request.email(), Role.OWNER);
    }

    /**
     * For somebody who has forgotten the password, if SignalFerry sends no email. The answer contains a link that is
     * valid for one day. Make sure that you give it to the right person: whoever has it can take over the account.
     */
    @PostMapping("/admin/password-resets")
    @ResponseStatus(HttpStatus.CREATED)
    PasswordResets.NewLink resetPassword(@Valid @RequestBody EmailRequest request) {
        return resets.createLink(request.email());
    }

    /**
     * For somebody who has lost the phone and the recovery codes: signing in asks only for the password again. Make
     * sure that it is really this person who asks.
     */
    @PostMapping("/admin/second-factor-resets")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void resetSecondFactor(@Valid @RequestBody EmailRequest request) {
        secondFactors.reset(request.email());
    }
}
