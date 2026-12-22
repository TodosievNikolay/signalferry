package io.github.todosievnikolay.signalferry.dashboard;

import io.github.todosievnikolay.signalferry.account.Member;
import io.github.todosievnikolay.signalferry.delivery.Delivery;
import io.github.todosievnikolay.signalferry.delivery.DeliveryService;
import io.github.todosievnikolay.signalferry.endpoint.EndpointService;
import io.github.todosievnikolay.signalferry.message.MessageService;
import io.github.todosievnikolay.signalferry.tenant.LimitService;
import io.github.todosievnikolay.signalferry.web.ConflictException;
import io.github.todosievnikolay.signalferry.web.HtmlController;
import java.util.UUID;
import org.jspecify.annotations.Nullable;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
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

    DeliveryPages(DashboardQueries queries, DeliveryService deliveries, MessageService messages,
            EndpointService endpoints, LimitService limits) {
        this.queries = queries;
        this.deliveries = deliveries;
        this.messages = messages;
        this.endpoints = endpoints;
        this.limits = limits;
    }

    @GetMapping("/app/deliveries")
    String list(@AuthenticationPrincipal Member member, @RequestParam(defaultValue = "") String consumer,
            @RequestParam(required = false) @Nullable UUID endpoint,
            @RequestParam(required = false) Delivery.@Nullable Status status,
            @RequestParam(required = false) @Nullable UUID cursor, Model model) {
        String key = consumer.replace("\0", "").strip();
        model.addAttribute("page", queries.deliveries(member.tenantId(),
                new DashboardQueries.DeliveryFilter(key.isEmpty() ? null : key, endpoint, status), cursor, LIMIT));
        model.addAttribute("consumer", key);
        model.addAttribute("endpoint", endpoint);
        // the heading tells people which endpoint the list is about
        model.addAttribute("endpointUrl", endpoint == null || key.isEmpty() ? null
                : endpoints.get(member.tenantId(), key, endpoint).url());
        model.addAttribute("status", status);
        model.addAttribute("firstPage", cursor == null);
        model.addAttribute("keptDays", limits.of(member.tenantId()).retentionDays());
        return "deliveries";
    }

    @GetMapping("/app/deliveries/{id}")
    String show(@AuthenticationPrincipal Member member, @PathVariable UUID id, Model model) {
        DeliveryRow row = queries.delivery(member.tenantId(), id);
        model.addAttribute("delivery", row);
        model.addAttribute("attempts", deliveries.get(member.tenantId(), id).attempts().reversed());
        model.addAttribute("body", messages.get(member.tenantId(), row.messageId()).body());
        return "delivery";
    }

    @PostMapping("/app/deliveries/{id}/retry")
    String retry(@AuthenticationPrincipal Member member, @PathVariable UUID id, RedirectAttributes redirect) {
        try {
            deliveries.retry(member.tenantId(), id);
        } catch (ConflictException e) {
            redirect.addFlashAttribute("problem", "An attempt is running right now. Wait for its result first.");
        }
        return "redirect:/app/deliveries/{id}";
    }
}
