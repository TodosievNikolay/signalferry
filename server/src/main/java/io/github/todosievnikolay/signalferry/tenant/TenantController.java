package io.github.todosievnikolay.signalferry.tenant;

import io.github.todosievnikolay.signalferry.web.Page;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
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
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@Tag(name = "Tenants and API keys")
class TenantController {

    private static final int MAX_RETENTION_DAYS = 3650;

    private final TenantService tenants;
    private final LimitService limits;

    TenantController(TenantService tenants, LimitService limits) {
        this.tenants = tenants;
        this.limits = limits;
    }

    /** PostgreSQL cannot store the NUL character, so it is rejected here instead of failing in the database. */
    record NameRequest(@NotBlank @Size(max = 200) @Pattern(regexp = "[^\\x00]*") String name) {
    }

    @PostMapping("/admin/tenants")
    @ResponseStatus(HttpStatus.CREATED)
    TenantService.NewTenant createTenant(@Valid @RequestBody NameRequest request) {
        return tenants.createTenant(request.name());
    }

    @GetMapping("/admin/tenants")
    Page<TenantService.Listed> listTenants(@RequestParam(required = false) UUID cursor,
            @RequestParam(defaultValue = "50") @Min(1) @Max(Page.MAX_LIMIT) int limit) {
        return tenants.list(cursor, limit);
    }

    record LimitsRequest(@Min(1) @Nullable Integer messagesPerSecond, @Min(1) @Nullable Integer endpoints,
            @Min(1) @Nullable Integer payloadBytes, @Min(1) @Max(MAX_RETENTION_DAYS) @Nullable Integer retentionDays,
            @Min(1) @Nullable Long messagesPerMonth) {
    }

    /**
     * Sets all limits of one tenant and returns what applies now. A value that is missing goes back to what the plan says
     * or to the default of the installation. A shorter {@code retentionDays} deletes older messages within minutes, and they cannot be
     * restored. New limits for messages count from the next request.
     */
    @PutMapping("/admin/tenants/{id}/limits")
    TenantLimits changeLimits(@PathVariable UUID id, @Valid @RequestBody LimitsRequest request) {
        return limits.change(id, new LimitService.Overrides(request.messagesPerSecond(), request.endpoints(),
                request.payloadBytes(), request.retentionDays(), request.messagesPerMonth()));
    }

    record PlanRequest(@NotBlank String plan) {
    }

    /**
     * Gives one tenant another plan and returns the limits that apply now. A plan with a shorter {@code retentionDays}
     * deletes older messages within minutes, and they cannot be restored. Endpoints over the new limit keep working.
     */
    @PutMapping("/admin/tenants/{id}/plan")
    TenantLimits changePlan(@PathVariable UUID id, @Valid @RequestBody PlanRequest request) {
        return limits.changePlan(id, request.plan());
    }

    /**
     * What your account may use. The answer to a message over the limit per second is 429; send it again a second later.
     * The answer to a message over the limit per month is 402, unless the limit is soft.
     */
    @GetMapping("/v1/limits")
    @NeedsRight({})
    TenantLimits limits(@AuthenticationPrincipal TenantPrincipal caller) {
        return caller.limits();
    }

    record KeyRequest(@NotBlank @Size(max = 200) @Pattern(regexp = "[^\\x00]*") String name,
            @Nullable @Size(min = 1) Set<@NotNull KeyRight> rights) {
    }

    /**
     * Without {@code rights} the key may do everything, also create other keys. Give an application only what it needs,
     * usually {@code ["SEND"]}. The rights of a key never change.
     */
    @PostMapping("/v1/api-keys")
    @ResponseStatus(HttpStatus.CREATED)
    TenantService.NewApiKey createKey(@AuthenticationPrincipal TenantPrincipal caller,
            @Valid @RequestBody KeyRequest request) {
        return tenants.createKey(caller.tenantId(), request.name(), request.rights());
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
