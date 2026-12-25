package io.github.todosievnikolay.signalferry.account;

import io.github.todosievnikolay.signalferry.tenant.TenantService;
import io.github.todosievnikolay.signalferry.web.ConflictException;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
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
@Tag(name = "Installation")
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

    /** @param email the address of this person */
    record EmailRequest(
            @NotBlank @Email @Size(max = Emails.MAX_LENGTH) @Pattern(regexp = "[^\\x00]*") String email) {
    }

    /**
     * Invite an owner. This is how the first person gets into the dashboard when sign-up is switched off, or a new owner when
     * the only one is gone. The answer contains a link that is valid for seven days. Give it to this person only: whoever
     * has it joins as an owner.
     *
     * @param id the id of the tenant
     * @throws NotFoundException there is no such tenant
     * @throws ConflictException there is already an account with this email address
     */
    @PostMapping("/admin/tenants/{id}/invitations")
    @ResponseStatus(HttpStatus.CREATED)
    InvitationService.NewInvitation invite(@PathVariable UUID id, @Valid @RequestBody EmailRequest request) {
        tenants.name(id);
        return invitations.invite(id, request.email(), Role.OWNER);
    }

    /**
     * Create a link for a new password. This is for somebody who has forgotten it, if SignalFerry sends no email. The link is
     * valid for one day. Make sure that you give it to the right person: whoever has it can take over the account.
     *
     * @throws NotFoundException there is no account with this email address
     */
    @PostMapping("/admin/password-resets")
    @ResponseStatus(HttpStatus.CREATED)
    PasswordResets.NewLink resetPassword(@Valid @RequestBody EmailRequest request) {
        return resets.createLink(request.email());
    }

    /**
     * Remove a second factor. This is for somebody who has lost the phone and the recovery codes: signing in asks only for the
     * password again. If the team requires a second factor, this person has to set up a new one before anything else. Make sure
     * that it is really this person who asks.
     *
     * @throws NotFoundException there is no account with this email address, or it has no second factor
     */
    @PostMapping("/admin/second-factor-resets")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void resetSecondFactor(@Valid @RequestBody EmailRequest request) {
        secondFactors.reset(request.email());
    }
}
