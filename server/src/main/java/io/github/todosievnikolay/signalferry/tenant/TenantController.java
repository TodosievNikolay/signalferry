package io.github.todosievnikolay.signalferry.tenant;

import io.github.todosievnikolay.signalferry.web.NotFoundException;
import io.github.todosievnikolay.signalferry.web.Page;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

/** For the operator of an installation. A tenant is a company that sends webhooks, with a team, keys and limits of its own. */
@RestController
@Tag(name = "Installation")
class TenantController {

    private static final int MAX_RETENTION_DAYS = 3650;

    private final TenantService tenants;
    private final LimitService limits;

    TenantController(TenantService tenants, LimitService limits) {
        this.tenants = tenants;
        this.limits = limits;
    }

    // PostgreSQL cannot store the NUL character, so it is rejected here instead of failing in the database
    /** @param name the name of the company */
    record NameRequest(@Schema(example = "Acme") @NotBlank @Size(max = 200) @Pattern(regexp = "[^\\x00]*") String name) {
    }

    /**
     * Create a tenant. This is a company that sends webhooks, with a team, keys and limits of its own. The answer contains its
     * first API key, and this is the only time that you see it.
     */
    @PostMapping("/admin/tenants")
    @ResponseStatus(HttpStatus.CREATED)
    TenantService.NewTenant createTenant(@Valid @RequestBody NameRequest request) {
        return tenants.createTenant(request.name());
    }

    /** List all tenants with their limits and what they have sent in this month. Newest first. */
    @GetMapping("/admin/tenants")
    Page<TenantService.Listed> listTenants(@RequestParam(required = false) UUID cursor,
            @RequestParam(defaultValue = "50") @Min(1) @Max(Page.MAX_LIMIT) int limit) {
        return tenants.list(cursor, limit);
    }

    /**
     * @param messagesPerSecond on average; short bursts may be higher
     * @param endpoints         how many all consumers may have together
     * @param payloadBytes      how large the payload of one message may be
     * @param retentionDays     messages and their deliveries are deleted after this time
     * @param messagesPerMonth  in a calendar month (UTC)
     */
    record LimitsRequest(@Min(1) @Nullable Integer messagesPerSecond, @Min(1) @Nullable Integer endpoints,
            @Min(1) @Nullable Integer payloadBytes, @Min(1) @Max(MAX_RETENTION_DAYS) @Nullable Integer retentionDays,
            @Min(1) @Nullable Long messagesPerMonth) {
    }

    /**
     * Set all limits of a tenant. The answer says what applies now. A value that is missing goes back to what the plan says or
     * to the default of the installation. A shorter {@code retentionDays} deletes older messages within minutes, and they
     * cannot be restored. New limits for messages count from the next request.
     *
     * @param id the id of the tenant
     * @throws NotFoundException there is no such tenant
     */
    @PutMapping("/admin/tenants/{id}/limits")
    TenantLimits changeLimits(@PathVariable UUID id, @Valid @RequestBody LimitsRequest request) {
        return limits.change(id, new LimitService.Overrides(request.messagesPerSecond(), request.endpoints(),
                request.payloadBytes(), request.retentionDays(), request.messagesPerMonth()));
    }

    /** @param plan the id of a plan from the settings of this installation */
    record PlanRequest(@NotBlank String plan) {
    }

    /**
     * Give a tenant another plan. The answer says which limits apply now. A plan with a shorter {@code retentionDays} deletes
     * older messages within minutes, and they cannot be restored. Endpoints over the new limit keep working.
     *
     * @param id the id of the tenant
     * @throws NotFoundException there is no such tenant
     */
    @PutMapping("/admin/tenants/{id}/plan")
    TenantLimits changePlan(@PathVariable UUID id, @Valid @RequestBody PlanRequest request) {
        return limits.changePlan(id, request.plan());
    }
}
