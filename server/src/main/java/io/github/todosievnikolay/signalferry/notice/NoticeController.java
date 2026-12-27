package io.github.todosievnikolay.signalferry.notice;

import io.github.todosievnikolay.signalferry.consumer.Consumer;
import io.github.todosievnikolay.signalferry.consumer.ConsumerService;
import io.github.todosievnikolay.signalferry.tenant.KeyRight;
import io.github.todosievnikolay.signalferry.tenant.NeedsRight;
import io.github.todosievnikolay.signalferry.tenant.TenantPrincipal;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.tags.Tag;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/v1/notices")
@Tag(name = "Notices")
class NoticeController {

    private final ConsumerService consumers;

    NoticeController(ConsumerService consumers) {
        this.consumers = consumers;
    }

    /** @param consumer the key of the consumer that gets the notices; null if they are off */
    record Notices(@Schema(example = "signalferry-notices-3f9a1c07be") @Nullable String consumer) {
    }

    /** See whether notices are on, and which consumer gets them. */
    @GetMapping
    @NeedsRight(KeyRight.READ)
    Notices get(@AuthenticationPrincipal TenantPrincipal caller) {
        return new Notices(consumers.forNotices(caller.tenantId()).map(Consumer::key).orElse(null));
    }

    /**
     * Turn notices on. SignalFerry creates a consumer for them, which stands for your own team. Add an endpoint to it, and there
     * you hear when endpoints of customers keep failing ({@code signalferry.endpoint.failing}), are switched off
     * ({@code signalferry.endpoint.disabled}) or work again ({@code signalferry.endpoint.recovered}), and when 80% or all messages
     * of the month are used up ({@code signalferry.usage.high}, {@code signalferry.usage.used_up}). Every notice has a text for
     * people in {@code text} and a page of the dashboard in {@code link}. A notice about endpoints lists all of them in
     * {@code endpoints}, and the next one comes after ten minutes at the earliest. Repeating the call changes nothing.
     */
    @PutMapping
    @NeedsRight(KeyRight.MANAGE)
    Notices turnOn(@AuthenticationPrincipal TenantPrincipal caller) {
        return new Notices(consumers.createForNotices(caller.tenantId()).key());
    }

    /** Turn notices off. This deletes their consumer with its endpoints and its history. */
    @DeleteMapping
    @NeedsRight(KeyRight.MANAGE)
    @ResponseStatus(HttpStatus.NO_CONTENT)
    void turnOff(@AuthenticationPrincipal TenantPrincipal caller) {
        consumers.deleteForNotices(caller.tenantId());
    }
}
