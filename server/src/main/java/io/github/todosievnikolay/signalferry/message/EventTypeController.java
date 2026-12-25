package io.github.todosievnikolay.signalferry.message;

import io.github.todosievnikolay.signalferry.tenant.KeyRight;
import io.github.todosievnikolay.signalferry.tenant.NeedsRight;
import io.github.todosievnikolay.signalferry.tenant.TenantPrincipal;
import io.github.todosievnikolay.signalferry.web.ConflictException;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import io.github.todosievnikolay.signalferry.web.Page;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;

@RestController
@RequestMapping("/v1/event-types")
@Tag(name = "Event types")
class EventTypeController {

    private final EventCatalogue catalogue;

    EventTypeController(EventCatalogue catalogue) {
        this.catalogue = catalogue;
    }

    /**
     * @param description what has happened when this event comes, in words for your customers
     * @param example     an invented payload, every customer can see it
     */
    record PutEventTypeRequest(
            @Schema(example = "An order was paid") @Nullable @Size(max = EventCatalogue.MAX_DESCRIPTION) @Pattern(regexp = "[^\\x00]*") String description,
            @Nullable JsonNode example) {
    }

    /**
     * Describe an event. Your customers see the list in the portal and choose from it. Repeating the call changes nothing, so
     * your application can describe its events whenever it starts. Events that are not in the list are delivered as well.
     *
     * @param name what you send as {@code eventType}, for example {@code order.paid}
     * @throws ConflictException the list is full
     */
    @PutMapping("/{name}")
    @NeedsRight({KeyRight.SEND, KeyRight.MANAGE})
    EventType put(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String name,
            @Valid @RequestBody PutEventTypeRequest request) {
        return catalogue.put(caller.tenantId(), name, request.description() == null ? "" : request.description(),
                request.example());
    }

    /** List all event types. They come sorted by name and all at once: {@code nextCursor} is always null. */
    @GetMapping
    @NeedsRight(KeyRight.READ)
    Page<EventType> list(@AuthenticationPrincipal TenantPrincipal caller) {
        return new Page<>(catalogue.list(caller.tenantId()), null);
    }

    /**
     * Remove an event type from the list. Only the description goes: endpoints that have chosen this event still get it.
     *
     * @param name the name of the event type
     * @throws NotFoundException it is not in the list
     */
    @DeleteMapping("/{name}")
    @NeedsRight(KeyRight.MANAGE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String name) {
        catalogue.delete(caller.tenantId(), name);
    }
}
