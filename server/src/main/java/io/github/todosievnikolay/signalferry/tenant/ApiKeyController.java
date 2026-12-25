package io.github.todosievnikolay.signalferry.tenant;

import io.github.todosievnikolay.signalferry.web.ConflictException;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Account")
class ApiKeyController {

    private final TenantService tenants;

    ApiKeyController(TenantService tenants) {
        this.tenants = tenants;
    }

    /**
     * See what your account may use. The answer to a message over the limit per second is 429; send it again a second later.
     * The answer to a message over the limit per month is 402, unless the limit is soft.
     */
    @GetMapping("/v1/limits")
    @NeedsRight({})
    TenantLimits limits(@AuthenticationPrincipal TenantPrincipal caller) {
        return caller.limits();
    }

    /**
     * @param name   helps you to recognise the key, for example the application that uses it
     * @param rights what the key may do; everything if this is missing
     */
    record KeyRequest(
            @Schema(example = "Shop server") @NotBlank @Size(max = 200) @Pattern(regexp = "[^\\x00]*") String name,
            @Schema(example = "[\"SEND\"]") @Nullable @Size(min = 1) Set<@NotNull KeyRight> rights) {
    }

    /**
     * Create an API key. Without {@code rights} the key may do everything, also create other keys. Give an application only
     * what it needs, usually {@code ["SEND"]}. The rights of a key never change, and you see the key only this one time.
     */
    @PostMapping("/v1/api-keys")
    @ResponseStatus(HttpStatus.CREATED)
    TenantService.NewApiKey createKey(@AuthenticationPrincipal TenantPrincipal caller,
            @Valid @RequestBody KeyRequest request) {
        return tenants.createKey(caller.tenantId(), request.name(), request.rights());
    }

    /** List all API keys. Newest first, with the revoked ones, but without the keys themselves. */
    @GetMapping("/v1/api-keys")
    List<ApiKey> listKeys(@AuthenticationPrincipal TenantPrincipal caller) {
        return tenants.listKeys(caller.tenantId());
    }

    /**
     * Revoke an API key. It stops working at once and cannot be restored.
     *
     * @param id the id of the key
     * @throws NotFoundException there is no such key
     * @throws ConflictException a key cannot revoke itself, so you do not lock yourself out
     */
    @DeleteMapping("/v1/api-keys/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void revokeKey(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable UUID id) {
        tenants.revokeKey(caller, id);
    }
}
