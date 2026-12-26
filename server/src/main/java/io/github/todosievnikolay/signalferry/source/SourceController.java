package io.github.todosievnikolay.signalferry.source;

import io.github.todosievnikolay.signalferry.tenant.KeyRight;
import io.github.todosievnikolay.signalferry.tenant.NeedsRight;
import io.github.todosievnikolay.signalferry.tenant.TenantPrincipal;
import io.github.todosievnikolay.signalferry.web.ConflictException;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import io.github.todosievnikolay.signalferry.web.Page;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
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
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/consumers/{consumer}/sources")
@Tag(name = "Sources")
class SourceController {

    private final SourceService sources;

    SourceController(SourceService sources) {
        this.sources = sources;
    }

    /**
     * @param name   what the names of its events begin with; a consumer cannot have two sources with the same name
     * @param sender who sends; STANDARD_WEBHOOKS for everybody whose headers begin with {@code webhook-} or {@code svix-}, and
     *               OTHER for a program that cannot sign
     */
    record CreateSourceRequest(@Schema(example = "github") @NotNull @Pattern(regexp = Source.NAME_PATTERN) String name,
            @Schema(example = "GITHUB") @NotNull Sender sender) {
    }

    /** @param secret what the sender shows; leave it out for GITHUB and OTHER, and SignalFerry creates a new one */
    record SetSecretRequest(@Nullable String secret) {
    }

    /**
     * Add a source. It gives you an address that you enter at the sender. What arrives there is delivered to the endpoints of this
     * consumer like your own messages, with your signature, and it counts like them.
     *
     * <p>For GITHUB and OTHER the answer contains a secret, and this is the only time that you see it. The other senders create the
     * secret themselves as soon as they know the address: send it with {@code PUT …/secret}, because until then everything is
     * refused.
     *
     * @throws NotFoundException there is no such consumer
     * @throws ConflictException the consumer has a source with this name, or you have as many sources as you may have
     */
    @PostMapping
    @NeedsRight(KeyRight.MANAGE)
    @ResponseStatus(HttpStatus.CREATED)
    SourceService.WithSecret create(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer,
            @Valid @RequestBody CreateSourceRequest request) {
        return sources.create(caller.tenantId(), consumer, request.name(), request.sender());
    }

    /**
     * List the sources of a consumer. They come sorted by name and all at once: {@code nextCursor} is always null.
     *
     * @throws NotFoundException there is no such consumer
     */
    @GetMapping
    @NeedsRight(KeyRight.READ)
    Page<Source> list(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer) {
        return new Page<>(sources.list(caller.tenantId(), consumer), null);
    }

    /**
     * Get one source. It shows when the last event has arrived, and why the last request was refused.
     *
     * @param id the id of the source
     * @throws NotFoundException there is no such source
     */
    @GetMapping("/{id}")
    @NeedsRight(KeyRight.READ)
    Source get(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer, @PathVariable UUID id) {
        return sources.get(caller.tenantId(), consumer, id);
    }

    /**
     * Set or replace the secret of a source. The old one stops working at once. For GITHUB and OTHER send an empty object, and the
     * answer contains a new secret.
     *
     * @param id the id of the source
     * @throws NotFoundException there is no such source
     */
    @PutMapping("/{id}/secret")
    @NeedsRight(KeyRight.MANAGE)
    SourceService.WithSecret setSecret(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer,
            @PathVariable UUID id, @Valid @RequestBody SetSecretRequest request) {
        return sources.setSecret(caller.tenantId(), consumer, id, request.secret());
    }

    /**
     * Delete a source. Its address stops working. What has already arrived there stays and is still delivered.
     *
     * @param id the id of the source
     * @throws NotFoundException there is no such source
     */
    @DeleteMapping("/{id}")
    @NeedsRight(KeyRight.MANAGE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void delete(@AuthenticationPrincipal TenantPrincipal caller, @PathVariable String consumer, @PathVariable UUID id) {
        sources.delete(caller.tenantId(), consumer, id);
    }
}
