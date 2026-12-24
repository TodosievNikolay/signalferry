package io.github.todosievnikolay.signalferry.dashboard;

import io.github.todosievnikolay.signalferry.delivery.Delivery;
import io.github.todosievnikolay.signalferry.delivery.DeliveryService;
import io.github.todosievnikolay.signalferry.endpoint.EndpointService;
import io.github.todosievnikolay.signalferry.message.MessageService;
import io.github.todosievnikolay.signalferry.portal.PortalLimits;
import io.github.todosievnikolay.signalferry.tenant.LimitService;
import io.github.todosievnikolay.signalferry.web.ConflictException;
import io.github.todosievnikolay.signalferry.web.HtmlController;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import io.github.todosievnikolay.signalferry.web.TooManyRequestsException;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@HtmlController
class DeliveryPages {

    private static final int LIMIT = 50;

    private final DashboardQueries queries;
    private final DeliveryService deliveries;
    private final MessageService messages;
    private final EndpointService endpoints;
    private final LimitService limits;
    private final PortalLimits portal;

    DeliveryPages(DashboardQueries queries, DeliveryService deliveries, MessageService messages,
            EndpointService endpoints, LimitService limits, PortalLimits portal) {
        this.queries = queries;
        this.deliveries = deliveries;
        this.messages = messages;
        this.endpoints = endpoints;
        this.limits = limits;
        this.portal = portal;
    }

    @GetMapping({"/app/deliveries", "/portal/deliveries"})
    String list(@RequestAttribute Scope scope, @RequestParam(defaultValue = "") String consumer,
            @RequestParam(required = false) @Nullable UUID endpoint,
            @RequestParam(required = false) Delivery.@Nullable Status status,
            @RequestParam(required = false) @Nullable UUID cursor, Model model) {
        // in the portal nobody chooses the consumer
        String key = scope.consumer() != null ? scope.consumer() : consumer.replace("\0", "").strip();
        model.addAttribute("page", queries.deliveries(scope.tenantId(),
                new DashboardQueries.DeliveryFilter(key.isEmpty() ? null : key, endpoint, status), cursor, LIMIT));
        model.addAttribute("consumer", key);
        model.addAttribute("endpoint", endpoint);
        // the heading tells people which endpoint the list is about
        model.addAttribute("endpointUrl", endpoint == null || key.isEmpty() ? null
                : endpoints.get(scope.tenantId(), key, endpoint).url());
        model.addAttribute("status", status);
        model.addAttribute("firstPage", cursor == null);
        model.addAttribute("keptDays", limits.of(scope.tenantId()).retentionDays());
        return "deliveries";
    }

    @GetMapping({"/app/deliveries/{id}", "/portal/deliveries/{id}"})
    String show(@RequestAttribute Scope scope, @PathVariable UUID id, Model model) {
        DeliveryRow row = find(scope, id);
        model.addAttribute("delivery", row);
        model.addAttribute("attempts", deliveries.get(scope.tenantId(), id).attempts().reversed());
        model.addAttribute("first", queries.firstInLine(row).orElse(null));
        model.addAttribute("body", messages.get(scope.tenantId(), row.messageId()).body());
        return "delivery";
    }

    @PostMapping({"/app/deliveries/{id}/retry", "/portal/deliveries/{id}/retry"})
    String retry(@RequestAttribute Scope scope, @PathVariable UUID id, RedirectAttributes redirect) {
        find(scope, id);
        try {
            if (scope.customer() != null) {
                portal.countSending(scope.customer());
            }
            deliveries.retry(scope.tenantId(), id);
        } catch (ConflictException e) {
            redirect.addFlashAttribute("problem", EndpointPages.sentence(e.getMessage()));
        } catch (TooManyRequestsException e) {
            redirect.addFlashAttribute("problem", EndpointPages.sentence(e.getMessage()));
        }
        return "redirect:" + scope.delivery(id);
    }

    @PostMapping({"/app/deliveries/{id}/skip", "/portal/deliveries/{id}/skip"})
    String skip(@RequestAttribute Scope scope, @PathVariable UUID id, RedirectAttributes redirect) {
        find(scope, id);
        try {
            deliveries.skip(scope.tenantId(), id);
        } catch (ConflictException e) {
            redirect.addFlashAttribute("problem", EndpointPages.sentence(e.getMessage()));
        }
        return "redirect:" + scope.delivery(id);
    }

    /** The services only know the tenant, so the consumer of a delivery is checked here. */
    private DeliveryRow find(Scope scope, UUID id) {
        DeliveryRow row = queries.delivery(scope.tenantId(), id);
        if (!scope.includes(row)) {
            throw new NotFoundException("delivery");
        }
        return row;
    }
}
