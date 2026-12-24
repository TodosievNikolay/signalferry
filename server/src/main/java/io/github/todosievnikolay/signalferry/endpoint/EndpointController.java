package io.github.todosievnikolay.signalferry.endpoint;

import io.github.todosievnikolay.signalferry.message.EventTypes;
import io.github.todosievnikolay.signalferry.tenant.KeyRight;
import io.github.todosievnikolay.signalferry.tenant.NeedsRight;
import io.github.todosievnikolay.signalferry.tenant.TenantPrincipal;
import io.github.todosievnikolay.signalferry.web.InvalidRequestException;
import io.github.todosievnikolay.signalferry.web.Page;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

@RestController
@RequestMapping("/v1/consumers/{consumer}/endpoints")
@Tag(name = "Endpoints")
class EndpointController {

    private final EndpointService endpoints;
    private final JsonMapper json;

    EndpointController(EndpointService endpoints, JsonMapper json) {
        this.endpoints = endpoints;
        this.json = json;
    }

    /** @param template JSON with placeholders such as {@code {{ data.id }}}, for receivers with a format of their own */
    record CreateEndpointRequest(
            @NotBlank String url,
            @Nullable @Size(max = 500) @Pattern(regexp = "[^\\x00]*") String description,
            @Nullable @Size(max = 100) List<@NotNull @Size(max = EventTypes.MAX_LENGTH)
                    @Pattern(regexp = EventTypes.FILTER_PATTERN) String> eventTypes,
            @Nullable JsonNode template) {
    }

    /** @param template missing: it stays as it is; null: events are sent as they are again */
    record UpdateEndpointRequest(
            @Nullable String url,
            @Nullable @Size(max = 500) @Pattern(regexp = "[^\\x00]*") String description,
            @Nullable @Size(max = 100) List<@NotNull @Size(max = EventTypes.MAX_LENGTH)
                    @Pattern(regexp = EventTypes.FILTER_PATTERN) String> eventTypes,
            @Nullable JsonNode template, @Nullable EndpointStatus status) {
    }

    record RotateSecretRequest(@Nullable @Min(0) @Max(168) Integer overlapHours) {
    }

    record SecretResponse(String secret) {
    }

    @PostMapping
    @NeedsRight(KeyRight.MANAGE)
    @ResponseStatus(HttpStatus.CREATED)
    EndpointService.NewEndpoint create(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer,
            @Valid @RequestBody CreateEndpointRequest request) {
        return endpoints.create(caller.tenantId(), consumer, request.url(),
                request.description() == null ? "" : request.description(),
                request.eventTypes() == null ? List.of() : request.eventTypes(),
                isNull(request.template()) ? null : json.writeValueAsString(request.template()), Integer.MAX_VALUE);
    }

    private static boolean isNull(@Nullable JsonNode value) {
        return value == null || value.isNull();
    }

    @GetMapping
    @NeedsRight(KeyRight.READ)
    Page<Endpoint> list(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer,
            @RequestParam(required = false) UUID cursor,
            @RequestParam(defaultValue = "50") @Min(1) @Max(Page.MAX_LIMIT) int limit) {
        return endpoints.list(caller.tenantId(), consumer, cursor, limit);
    }

    @GetMapping("/{id}")
    @NeedsRight(KeyRight.READ)
    Endpoint get(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer, @PathVariable UUID id) {
        return endpoints.get(caller.tenantId(), consumer, id);
    }

    @PatchMapping("/{id}")
    @NeedsRight(KeyRight.MANAGE)
    Endpoint update(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer,
            @PathVariable UUID id, @Valid @RequestBody UpdateEndpointRequest request) {
        if (request.status() == EndpointStatus.DISABLED) {
            throw new InvalidRequestException("only SignalFerry disables endpoints; use PAUSED or delete the endpoint");
        }
        return endpoints.update(caller.tenantId(), consumer, id, new EndpointService.Changes(
                request.url(), request.description(), request.eventTypes(), request.template() == null ? null
                        : isNull(request.template()) ? "" : json.writeValueAsString(request.template()), request.status()));
    }

    @DeleteMapping("/{id}")
    @NeedsRight(KeyRight.MANAGE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer, @PathVariable UUID id) {
        endpoints.delete(caller.tenantId(), consumer, id);
    }

    /** The old secret keeps working for {@code overlapHours}, 24 by default. */
    @PostMapping("/{id}/rotate-secret")
    @NeedsRight(KeyRight.MANAGE)
    SecretResponse rotateSecret(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer,
            @PathVariable UUID id, @Valid @RequestBody RotateSecretRequest request) {
        int hours = request.overlapHours() == null ? 24 : request.overlapHours();
        return new SecretResponse(endpoints.rotateSecret(caller.tenantId(), consumer, id, Duration.ofHours(hours)));
    }
}
