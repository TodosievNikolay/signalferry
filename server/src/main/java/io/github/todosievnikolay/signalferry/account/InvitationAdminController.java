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

/** How the first person gets into the dashboard when sign-up is switched off. */
@RestController
@Tag(name = "Tenants and API keys")
class InvitationAdminController {

    private final InvitationService invitations;
    private final TenantService tenants;

    InvitationAdminController(InvitationService invitations, TenantService tenants) {
        this.invitations = invitations;
        this.tenants = tenants;
    }

    record InviteRequest(
            @NotBlank @Email @Size(max = Emails.MAX_LENGTH) @Pattern(regexp = "[^\\x00]*") String email) {
    }

    /** The answer contains a link that is valid for seven days. Give it to this person only: whoever has it can join. */
    @PostMapping("/admin/tenants/{id}/invitations")
    @ResponseStatus(HttpStatus.CREATED)
    InvitationService.NewInvitation invite(@PathVariable UUID id, @Valid @RequestBody InviteRequest request) {
        tenants.name(id);
        return invitations.invite(id, request.email());
    }
}
