package io.github.todosievnikolay.signalferry.endpoint;

import io.github.todosievnikolay.signalferry.condition.Condition;
import io.github.todosievnikolay.signalferry.message.EventTypes;
import io.github.todosievnikolay.signalferry.tenant.KeyRight;
import io.github.todosievnikolay.signalferry.tenant.NeedsRight;
import io.github.todosievnikolay.signalferry.tenant.TenantPrincipal;
import io.github.todosievnikolay.signalferry.web.ConflictException;
import io.github.todosievnikolay.signalferry.web.InvalidRequestException;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import io.github.todosievnikolay.signalferry.web.Page;
import io.swagger.v3.oas.annotations.media.Schema;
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
import java.util.Map;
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

    /**
     * @param url         where webhooks go to; it has to use https and a public address
     * @param description a note for you and your customer
     * @param eventTypes  what this endpoint gets, {@code invoice.*} for every event that starts with {@code invoice.}; it gets
     *                    all events if this is missing or empty
     * @param conditions  what the content of an event has to look like, for example only orders from Poland; all of them have to
     *                    be true. Test events are always sent
     * @param template    what the body looks like, for receivers with a format of their own: JSON with placeholders such as
     *                    <code>{{ data.id }}</code>; without it, the receiver gets the event as it is
     * @param headers     what every request carries in addition, for example the key that the receiver wants to see; the values
     *                    are encrypted and never shown again
     */
    record CreateEndpointRequest(
            @Schema(example = "https://shop.example.com/webhooks") @NotBlank String url,
            @Nullable @Size(max = 500) @Pattern(regexp = "[^\\x00]*") String description,
            @Nullable @Size(max = 100) List<@NotNull @Size(max = EventTypes.MAX_LENGTH)
                    @Pattern(regexp = EventTypes.FILTER_PATTERN) String> eventTypes,
            @Nullable List<@NotNull @Valid Condition> conditions,
            @Nullable JsonNode template,
            @Schema(example = "{\"Authorization\": \"Bearer 7d5f1c\"}") @Nullable Map<String, @Nullable String> headers) {
    }

    /**
     * @param url         where webhooks go to from now on; this also ends the break that SignalFerry makes after many failures.
     *                    Headers do not move to a new URL by themselves: give their values again, or null
     * @param description a note for you and your customer
     * @param eventTypes  an empty list means all events
     * @param conditions  they replace the old ones; an empty list means that the content of an event does not matter any more
     * @param template    null removes it: the receiver gets the events as they are again
     * @param headers     the ones that change: a value adds or replaces a header, null removes it
     * @param status      PAUSED: new events wait until it is ACTIVE again, but not longer than you keep messages; you cannot
     *                    set DISABLED
     */
    record UpdateEndpointRequest(
            @Nullable String url,
            @Nullable @Size(max = 500) @Pattern(regexp = "[^\\x00]*") String description,
            @Nullable @Size(max = 100) List<@NotNull @Size(max = EventTypes.MAX_LENGTH)
                    @Pattern(regexp = EventTypes.FILTER_PATTERN) String> eventTypes,
            @Nullable List<@NotNull @Valid Condition> conditions,
            @Nullable JsonNode template,
            @Schema(example = "{\"Authorization\": \"Bearer 7d5f1c\"}") @Nullable Map<String, @Nullable String> headers,
            @Nullable EndpointStatus status) {
    }

    /** @param overlapHours how long the old secret keeps working; 24 if it is missing, and 0 stops it at once */
    record RotateSecretRequest(@Nullable @Min(0) @Max(168) Integer overlapHours) {
    }

    /** @param secret shown only once; the receiver needs it to verify signatures */
    record SecretResponse(String secret) {
    }

    /**
     * Add an endpoint. The answer contains the signing secret, and this is the only time that you see it: give it to your
     * customer, whose server verifies with it that a webhook comes from you.
     *
     * @throws NotFoundException there is no such consumer
     * @throws ConflictException you have as many endpoints as you may have
     */
    @PostMapping
    @NeedsRight(KeyRight.MANAGE)
    @ResponseStatus(HttpStatus.CREATED)
    EndpointService.NewEndpoint create(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer,
            @Valid @RequestBody CreateEndpointRequest request) {
        return endpoints.create(caller.tenantId(), consumer, request.url(),
                request.description() == null ? "" : request.description(),
                request.eventTypes() == null ? List.of() : request.eventTypes(),
                request.conditions() == null ? List.of() : request.conditions(),
                isNull(request.template()) ? null : json.writeValueAsString(request.template()), orNone(request.headers()),
                Integer.MAX_VALUE);
    }

    private static Map<String, @Nullable String> orNone(@Nullable Map<String, @Nullable String> headers) {
        return headers == null ? Map.of() : headers;
    }

    private static boolean isNull(@Nullable JsonNode value) {
        return value == null || value.isNull();
    }

    /**
     * List the endpoints of a consumer. Newest first.
     *
     * @throws NotFoundException there is no such consumer
     */
    @GetMapping
    @NeedsRight(KeyRight.READ)
    Page<Endpoint> list(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer,
            @RequestParam(required = false) UUID cursor,
            @RequestParam(defaultValue = "50") @Min(1) @Max(Page.MAX_LIMIT) int limit) {
        return endpoints.list(caller.tenantId(), consumer, cursor, limit);
    }

    /**
     * Get one endpoint. {@code health} shows whether its server has answered lately.
     *
     * @param id the id of the endpoint
     * @throws NotFoundException there is no such endpoint
     */
    @GetMapping("/{id}")
    @NeedsRight(KeyRight.READ)
    Endpoint get(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer, @PathVariable UUID id) {
        return endpoints.get(caller.tenantId(), consumer, id);
    }

    /**
     * Change an endpoint. What is missing in the request stays as it is. With {@code "status": "ACTIVE"} you also switch an
     * endpoint on again that SignalFerry has switched off.
     *
     * @param id the id of the endpoint
     * @throws NotFoundException there is no such endpoint
     */
    @PatchMapping("/{id}")
    @NeedsRight(KeyRight.MANAGE)
    Endpoint update(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer,
            @PathVariable UUID id, @Valid @RequestBody UpdateEndpointRequest request) {
        if (request.status() == EndpointStatus.DISABLED) {
            throw new InvalidRequestException("only SignalFerry disables endpoints; use PAUSED or delete the endpoint");
        }
        return endpoints.update(caller.tenantId(), consumer, id, new EndpointService.Changes(
                request.url(), request.description(), request.eventTypes(), request.conditions(), request.template() == null ? null
                        : isNull(request.template()) ? "" : json.writeValueAsString(request.template()),
                orNone(request.headers()), request.status()));
    }

    /**
     * Delete an endpoint. This also deletes its deliveries, the messages stay. If it should only stop for a while, pause it.
     *
     * @param id the id of the endpoint
     * @throws NotFoundException there is no such endpoint
     */
    @DeleteMapping("/{id}")
    @NeedsRight(KeyRight.MANAGE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer, @PathVariable UUID id) {
        endpoints.delete(caller.tenantId(), consumer, id);
    }

    /**
     * Replace the signing secret. Until {@code overlapHours} are over, webhooks carry a signature for the old secret and one
     * for the new, so your customer can change it at any time in between and loses nothing.
     *
     * @param id the id of the endpoint
     * @throws NotFoundException there is no such endpoint
     */
    @PostMapping("/{id}/rotate-secret")
    @NeedsRight(KeyRight.MANAGE)
    SecretResponse rotateSecret(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer,
            @PathVariable UUID id, @Valid @RequestBody RotateSecretRequest request) {
        int hours = request.overlapHours() == null ? 24 : request.overlapHours();
        return new SecretResponse(endpoints.rotateSecret(caller.tenantId(), consumer, id, Duration.ofHours(hours)));
    }
}
