package io.github.todosievnikolay.signalferry.dashboard;

import io.github.todosievnikolay.signalferry.account.Member;
import io.github.todosievnikolay.signalferry.account.Role;
import io.github.todosievnikolay.signalferry.consumer.ConsumerService;
import io.github.todosievnikolay.signalferry.delivery.DeliveryService;
import io.github.todosievnikolay.signalferry.endpoint.Endpoint;
import io.github.todosievnikolay.signalferry.endpoint.EndpointService;
import io.github.todosievnikolay.signalferry.endpoint.EndpointStatus;
import io.github.todosievnikolay.signalferry.message.EventTypes;
import io.github.todosievnikolay.signalferry.message.MessageService;
import io.github.todosievnikolay.signalferry.web.HtmlController;
import io.github.todosievnikolay.signalferry.web.ConflictException;
import io.github.todosievnikolay.signalferry.web.InvalidRequestException;
import io.github.todosievnikolay.signalferry.web.TooManyRequestsException;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;

@HtmlController
@RequestMapping("/app/consumers/{consumer}/endpoints")
class EndpointPages {

    private static final int RECENT = 10;
    private static final int MAX_EVENT_TYPES = 100;
    private static final int MAX_DESCRIPTION = 500;
    private static final List<Integer> OVERLAP_HOURS = List.of(0, 1, 24, 72, 168);
    private static final List<Integer> REPLAY_HOURS = List.of(1, 24, 72, 168);

    private final EndpointService endpoints;
    private final ConsumerService consumers;
    private final DeliveryService deliveries;
    private final MessageService messages;
    private final DashboardQueries queries;

    EndpointPages(EndpointService endpoints, ConsumerService consumers, DeliveryService deliveries,
            MessageService messages, DashboardQueries queries) {
        this.endpoints = endpoints;
        this.consumers = consumers;
        this.deliveries = deliveries;
        this.messages = messages;
        this.queries = queries;
    }

    /** What people typed, kept as it is so that a mistake can be corrected. */
    public record Form(String url, String description, String eventTypes) {

        List<String> types() {
            return Arrays.stream(eventTypes.split("[,;\\s]+")).filter(type -> !type.isEmpty()).distinct().toList();
        }

        Map<String, String> errors() {
            Map<String, String> errors = new HashMap<>();
            Optional<String> wrong = types().stream()
                    .filter(type -> type.length() > EventTypes.MAX_LENGTH || !type.matches(EventTypes.FILTER_PATTERN)).findFirst();
            wrong.ifPresent(type -> errors.put("eventTypes",
                    "\"" + type + "\" is not an event type. Examples: invoice.paid, invoice.*"));
            if (types().size() > MAX_EVENT_TYPES) {
                errors.put("eventTypes", MAX_EVENT_TYPES + " event types are the limit. Use invoice.* for a whole group.");
            }
            if (description.length() > MAX_DESCRIPTION || description.indexOf('\0') >= 0) {
                errors.put("description", MAX_DESCRIPTION + " characters are the limit.");
            }
            if (url.isBlank()) {
                errors.put("url", "Enter the URL that receives the webhooks.");
            }
            return errors;
        }
    }

    static EndpointState state(Endpoint endpoint) {
        return EndpointState.of(endpoint.status(), endpoint.health().consecutiveFailures(),
                endpoint.health().circuitOpenUntil());
    }

    @GetMapping("/new")
    @RequiresRole(Role.EDITOR)
    String create(@AuthenticationPrincipal Member member, @PathVariable String consumer, Model model) {
        return form(member, consumer, null, new Form("", "", ""), Map.of(), model);
    }

    /** Answers with the page itself and no redirect: the secret is shown once and must not end up in the session. */
    @PostMapping("/new")
    String create(@AuthenticationPrincipal Member member, @PathVariable String consumer, @RequestParam String url,
            @RequestParam String description, @RequestParam String eventTypes, Model model, HttpServletResponse response) {
        Form form = new Form(url, description, eventTypes);
        Map<String, String> errors = form.errors();
        if (errors.isEmpty()) {
            try {
                EndpointService.NewEndpoint created = endpoints.create(member.tenantId(), consumer, url.strip(),
                        description.strip(), form.types());
                return secret(consumer, created.endpoint(), created.secret(), "Endpoint created", model);
            } catch (InvalidRequestException e) {
                errors.put("url", sentence(e.getMessage()));
            } catch (ConflictException e) {
                errors.put("form", sentence(e.getMessage()) + " Delete one that is not needed any more.");
            }
        }
        response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
        return form(member, consumer, null, form, errors, model);
    }

    @GetMapping("/{id}")
    String show(@AuthenticationPrincipal Member member, @PathVariable String consumer, @PathVariable UUID id, Model model) {
        Endpoint endpoint = endpoints.get(member.tenantId(), consumer, id);
        model.addAttribute("consumer", consumers.get(member.tenantId(), consumer));
        model.addAttribute("endpoint", endpoint);
        model.addAttribute("state", state(endpoint));
        model.addAttribute("counts", queries.counts(List.of(id)).getOrDefault(id, DashboardQueries.Counts.NONE));
        model.addAttribute("deliveries", queries.deliveries(member.tenantId(),
                new DashboardQueries.DeliveryFilter(null, id, null), null, RECENT));
        return "endpoint";
    }

    @GetMapping("/{id}/edit")
    @RequiresRole(Role.EDITOR)
    String edit(@AuthenticationPrincipal Member member, @PathVariable String consumer, @PathVariable UUID id, Model model) {
        Endpoint endpoint = endpoints.get(member.tenantId(), consumer, id);
        return form(member, consumer, endpoint, new Form(endpoint.url(), endpoint.description(),
                String.join(", ", endpoint.eventTypes())), Map.of(), model);
    }

    @PostMapping("/{id}/edit")
    String edit(@AuthenticationPrincipal Member member, @PathVariable String consumer, @PathVariable UUID id,
            @RequestParam String url, @RequestParam String description, @RequestParam String eventTypes, Model model,
            HttpServletResponse response, RedirectAttributes redirect) {
        Endpoint endpoint = endpoints.get(member.tenantId(), consumer, id);
        Form form = new Form(url, description, eventTypes);
        Map<String, String> errors = form.errors();
        if (errors.isEmpty()) {
            try {
                // an unchanged URL is no fresh start, so the failure counters must stay
                String newUrl = url.strip().equals(endpoint.url()) ? null : url.strip();
                endpoints.update(member.tenantId(), consumer, id,
                        new EndpointService.Changes(newUrl, description.strip(), form.types(), null));
                redirect.addFlashAttribute("notice", "Changes saved.");
                return "redirect:/app/consumers/{consumer}/endpoints/{id}";
            } catch (InvalidRequestException e) {
                errors.put("url", sentence(e.getMessage()));
            }
        }
        response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
        return form(member, consumer, endpoint, form, errors, model);
    }

    @PostMapping("/{id}/test")
    String test(@AuthenticationPrincipal Member member, @PathVariable String consumer, @PathVariable UUID id,
            RedirectAttributes redirect) {
        try {
            return "redirect:/app/deliveries/" + messages.sendTest(member.tenantId(), consumer, id).deliveryId();
        } catch (ConflictException | TooManyRequestsException e) {
            redirect.addFlashAttribute("problem", sentence(e.getMessage()));
            return "redirect:/app/consumers/{consumer}/endpoints/{id}";
        }
    }

    @PostMapping("/{id}/activate")
    String activate(@AuthenticationPrincipal Member member, @PathVariable String consumer, @PathVariable UUID id,
            RedirectAttributes redirect) {
        return switchTo(member, consumer, id, EndpointStatus.ACTIVE, "The endpoint is active again.", redirect);
    }

    @PostMapping("/{id}/pause")
    String pause(@AuthenticationPrincipal Member member, @PathVariable String consumer, @PathVariable UUID id,
            RedirectAttributes redirect) {
        return switchTo(member, consumer, id, EndpointStatus.PAUSED,
                "The endpoint is paused. New webhooks wait until you activate it.", redirect);
    }

    @PostMapping("/{id}/replay")
    String replay(@AuthenticationPrincipal Member member, @PathVariable String consumer, @PathVariable UUID id,
            @RequestParam int hours, RedirectAttributes redirect) {
        if (!REPLAY_HOURS.contains(hours)) {
            throw new InvalidRequestException("unknown period");
        }
        int count = deliveries.replayFailed(member.tenantId(), consumer, id, Instant.now().minus(Duration.ofHours(hours)));
        redirect.addFlashAttribute("notice", count == 0 ? "Nothing has failed in this period."
                : count == 1 ? "1 delivery is sent again." : count + " deliveries are sent again.");
        return "redirect:/app/consumers/{consumer}/endpoints/{id}";
    }

    @PostMapping("/{id}/rotate-secret")
    String rotateSecret(@AuthenticationPrincipal Member member, @PathVariable String consumer, @PathVariable UUID id,
            @RequestParam int hours, Model model) {
        if (!OVERLAP_HOURS.contains(hours)) {
            throw new InvalidRequestException("unknown period");
        }
        String secret = endpoints.rotateSecret(member.tenantId(), consumer, id, Duration.ofHours(hours));
        return secret(consumer, endpoints.get(member.tenantId(), consumer, id), secret, "New signing secret", model);
    }

    @PostMapping("/{id}/delete")
    String delete(@AuthenticationPrincipal Member member, @PathVariable String consumer, @PathVariable UUID id,
            RedirectAttributes redirect) {
        endpoints.delete(member.tenantId(), consumer, id);
        redirect.addFlashAttribute("notice", "Endpoint deleted.");
        return "redirect:/app/consumers/" + consumer;
    }

    private String switchTo(Member member, String consumer, UUID id, EndpointStatus status, String notice,
            RedirectAttributes redirect) {
        endpoints.update(member.tenantId(), consumer, id, new EndpointService.Changes(null, null, null, status));
        redirect.addFlashAttribute("notice", notice);
        return "redirect:/app/consumers/{consumer}/endpoints/{id}";
    }

    private String form(Member member, String consumer, Endpoint endpoint, Form form, Map<String, String> errors, Model model) {
        model.addAttribute("consumer", consumers.get(member.tenantId(), consumer));
        model.addAttribute("endpoint", endpoint);
        model.addAttribute("form", form);
        model.addAttribute("errors", errors);
        return "endpoint-form";
    }

    private static String secret(String consumer, Endpoint endpoint, String secret, String title, Model model) {
        model.addAttribute("consumerKey", consumer);
        model.addAttribute("endpoint", endpoint);
        model.addAttribute("secret", secret);
        model.addAttribute("title", title);
        return "endpoint-secret";
    }

    /** The messages of the API start in lower case. */
    private static String sentence(String message) {
        return Character.toUpperCase(message.charAt(0)) + message.substring(1) + ".";
    }
}
