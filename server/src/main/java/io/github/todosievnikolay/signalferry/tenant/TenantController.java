package io.github.todosievnikolay.signalferry.tenant;

import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.List;
import java.util.UUID;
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
@Tag(name = "Tenants and API keys")
class TenantController {

    private final TenantService tenants;

    TenantController(TenantService tenants) {
        this.tenants = tenants;
    }

    /** PostgreSQL cannot store the NUL character, so it is rejected here instead of failing in the database. */
    record NameRequest(@NotBlank @Size(max = 200) @Pattern(regexp = "[^\\x00]*") String name) {
    }

    @PostMapping("/admin/tenants")
    @ResponseStatus(HttpStatus.CREATED)
    TenantService.NewTenant createTenant(@Valid @RequestBody NameRequest request) {
        return tenants.createTenant(request.name());
    }

    @PostMapping("/v1/api-keys")
    @ResponseStatus(HttpStatus.CREATED)
    TenantService.NewApiKey createKey(@AuthenticationPrincipal TenantPrincipal caller,
            @Valid @RequestBody NameRequest request) {
        return tenants.createKey(caller.tenantId(), request.name());
    }

    @GetMapping("/v1/api-keys")
    List<ApiKey> listKeys(@AuthenticationPrincipal TenantPrincipal caller) {
        return tenants.listKeys(caller.tenantId());
    }

    @DeleteMapping("/v1/api-keys/{id}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void revokeKey(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable UUID id) {
        tenants.revokeKey(caller, id);
    }
}
