package io.github.todosievnikolay.signalferry.portal;

import io.github.todosievnikolay.signalferry.tenant.KeyRight;
import io.github.todosievnikolay.signalferry.tenant.NeedsRight;
import io.github.todosievnikolay.signalferry.tenant.TenantPrincipal;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/consumers/{consumer}/portal-links")
@Tag(name = "Portal")
class PortalLinkController {

    private static final int DEFAULT_MINUTES = 10;
    private static final int MAX_MINUTES = 7 * 24 * 60;

    private final PortalAccess access;

    PortalLinkController(PortalAccess access) {
        this.access = access;
    }

    /**
     * @param returnUrl    where the link back to your application goes; without it there is none
     * @param validMinutes how long the link can be opened, 10 if it is missing; whoever is in the portal by then can stay longer
     */
    record PortalLinkRequest(@Schema(example = "https://app.example.com/settings") @Nullable @Size(max = 2000) String returnUrl,
            @Nullable @Min(1) @Max(MAX_MINUTES) Integer validMinutes) {

        static final PortalLinkRequest DEFAULT = new PortalLinkRequest(null, null);
    }

    /**
     * Create a link into the portal. Whoever opens it can manage the endpoints of this consumer and see its deliveries,
     * without an account. Create the link when your customer clicks on "Webhooks" in your application, and redirect to it.
     *
     * @throws NotFoundException there is no such consumer
     */
    @PostMapping
    @NeedsRight(KeyRight.PORTAL)
    @ResponseStatus(HttpStatus.CREATED)
    PortalAccess.Link create(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer,
            @Valid @RequestBody(required = false) @Nullable PortalLinkRequest body) {
        PortalLinkRequest request = body == null ? PortalLinkRequest.DEFAULT : body;
        int minutes = request.validMinutes() == null ? DEFAULT_MINUTES : request.validMinutes();
        return access.createLink(caller.tenantId(), consumer, request.returnUrl(), Duration.ofMinutes(minutes));
    }

    /**
     * End all access to the portal. All links of this consumer stop working, and everybody who came in through one is signed
     * out at once.
     *
     * @throws NotFoundException there is no such consumer
     */
    @DeleteMapping
    @NeedsRight(KeyRight.PORTAL)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void end(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer) {
        access.endAll(caller.tenantId(), consumer);
    }
}
