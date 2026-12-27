package io.github.todosievnikolay.signalferry.dashboard;

import io.github.todosievnikolay.signalferry.account.Role;
import io.github.todosievnikolay.signalferry.consumer.Consumer;
import io.github.todosievnikolay.signalferry.consumer.ConsumerService;
import io.github.todosievnikolay.signalferry.delivery.DeliveryService;
import io.github.todosievnikolay.signalferry.endpoint.Endpoint;
import io.github.todosievnikolay.signalferry.endpoint.EndpointLimitException;
import io.github.todosievnikolay.signalferry.endpoint.EndpointService;
import io.github.todosievnikolay.signalferry.endpoint.EndpointStatus;
import io.github.todosievnikolay.signalferry.message.EventCatalogue;
import io.github.todosievnikolay.signalferry.message.EventType;
import io.github.todosievnikolay.signalferry.message.EventTypes;
import io.github.todosievnikolay.signalferry.message.MessageService;
import io.github.todosievnikolay.signalferry.portal.PortalLimits;
import io.github.todosievnikolay.signalferry.source.Source;
import io.github.todosievnikolay.signalferry.source.SourceService;
import io.github.todosievnikolay.signalferry.template.Starter;
import io.github.todosievnikolay.signalferry.web.ConflictException;
import io.github.todosievnikolay.signalferry.web.HtmlController;
import io.github.todosievnikolay.signalferry.web.InvalidRequestException;
import io.github.todosievnikolay.signalferry.web.MonthlyLimitException;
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
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import tools.jackson.databind.json.JsonMapper;

@HtmlController
@RequestMapping({"/app/consumers/{consumer}/endpoints", "/portal/endpoints"})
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
    private final PortalLimits portal;
    private final EventCatalogue catalogue;
    private final SourceService sources;
    private final JsonMapper json;

    EndpointPages(EndpointService endpoints, ConsumerService consumers, DeliveryService deliveries,
            MessageService messages, DashboardQueries queries, PortalLimits portal, EventCatalogue catalogue,
            SourceService sources, JsonMapper json) {
        this.endpoints = endpoints;
        this.consumers = consumers;
        this.deliveries = deliveries;
        this.messages = messages;
        this.queries = queries;
        this.portal = portal;
        this.catalogue = catalogue;
        this.sources = sources;
        this.json = json;
    }

    /**
     * What people typed, kept as it is so that a mistake can be corrected.
     *
     * @param eventTypes names with commas between them, which is also how Spring passes on several check boxes
     * @param events     "every" or "some"; null if the form has a text field, because there is no list
     */
    public record Form(String url, String description, String eventTypes, @Nullable String events) {

        static Form of(Endpoint endpoint) {
            return new Form(endpoint.url(), endpoint.description(), String.join(", ", endpoint.eventTypes()), null);
        }

        /** Which of the two is selected. */
        public boolean onlySome() {
            return events == null ? !chosen().isEmpty() : events.equals("some");
        }

        List<String> chosen() {
            return Arrays.stream(eventTypes.split("[,;\\s]+")).filter(type -> !type.isEmpty()).distinct().toList();
        }

        /** Check boxes keep their state while they are hidden, but then they do not count. */
        List<String> types() {
            return onlySome() ? chosen() : List.of();
        }

        Map<String, String> errors() {
            Map<String, String> errors = new HashMap<>();
            Optional<String> wrong = types().stream()
                    .filter(type -> type.length() > EventTypes.MAX_LENGTH || !type.matches(EventTypes.FILTER_PATTERN)).findFirst();
            wrong.ifPresent(type -> errors.put("eventTypes",
                    "\"" + type + "\" is not an event type. Examples: invoice.paid, invoice.*"));
            if (types().isEmpty() && onlySome()) {
                errors.put("eventTypes", "Choose at least one event, or every event.");
            }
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

    /** @param eventTypes what is chosen at first, for links from pages that are about certain events */
    @GetMapping("/new")
    @RequiresRole(Role.EDITOR)
    String create(@RequestAttribute Scope scope, @RequestParam(defaultValue = "") String eventTypes, Model model) {
        return form(scope, null, new Form("", "", eventTypes, null), Map.of(), model);
    }

    /** Answers with the page itself and no redirect: the secret is shown once and must not end up in the session. */
    @PostMapping("/new")
    String create(@RequestAttribute Scope scope, @RequestParam String url, @RequestParam String description,
            @RequestParam(defaultValue = "") String eventTypes, @RequestParam(required = false) @Nullable String events,
            Model model, HttpServletResponse response, RedirectAttributes redirect) {
        Form form = new Form(url, description, eventTypes, events);
        Map<String, String> errors = form.errors();
        if (errors.isEmpty()) {
            // what is in a notice is known, so nobody has to write a template
            Starter starter = consumers.get(scope.tenantId(), scope.requiredConsumer()).forNotices()
                    ? Starter.of(url.strip()).orElse(null) : null;
            try {
                EndpointService.NewEndpoint created = endpoints.create(scope.tenantId(), scope.requiredConsumer(), url.strip(),
                        description.strip(), form.types(), List.of(), starter == null ? null : starter.forNotices(json), Map.of(),
                        scope.portal() ? portal.endpoints() : Integer.MAX_VALUE);
                if (starter != null) {
                    // a chat does not check signatures, so nobody needs the secret
                    redirect.addFlashAttribute("notice", "Endpoint added. Send a test event, and it appears in " + starter.label() + ".");
                    return "redirect:" + endpoint(scope, created.endpoint().id());
                }
                return secret(scope, created.endpoint(), created.secret(), "Endpoint created", model);
            } catch (InvalidRequestException e) {
                errors.put("url", sentence(e.getMessage()));
            } catch (EndpointLimitException e) {
                // the number of the tenant would mean nothing to its customer, who cannot do anything about it
                errors.put("form", scope.customer() != null && e.ofTenant()
                        ? "No endpoint can be added at the moment. Please ask " + scope.customer().company() + " about it."
                        : sentence(e.getMessage()) + " Delete one that is not needed any more.");
            }
        }
        response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
        return form(scope, null, form, errors, model);
    }

    @GetMapping("/{id}")
    String show(@RequestAttribute Scope scope, @PathVariable UUID id, Model model) {
        Endpoint endpoint = endpoints.get(scope.tenantId(), scope.requiredConsumer(), id);
        Consumer consumer = consumers.get(scope.tenantId(), scope.requiredConsumer());
        model.addAttribute("consumer", consumer);
        model.addAttribute("endpoint", endpoint);
        model.addAttribute("state", state(endpoint));
        model.addAttribute("counts", queries.counts(List.of(id)).getOrDefault(id, DashboardQueries.Counts.NONE));
        model.addAttribute("deliveries", queries.deliveries(scope.tenantId(),
                new DashboardQueries.DeliveryFilter(null, id, null), null, RECENT));
        // an example of something that this endpoint never gets would only confuse
        model.addAttribute("examples", catalogue.listFor(scope.tenantId(), consumer).stream()
                .filter(type -> type.example() != null).map(EventType::name)
                .filter(type -> EventTypes.matches(endpoint.eventTypes(), type)).toList());
        model.addAttribute("needsTemplate", endpoint.template() != null ? null : Starter.of(endpoint.url()).orElse(null));
        return "endpoint";
    }

    @GetMapping("/{id}/edit")
    @RequiresRole(Role.EDITOR)
    String edit(@RequestAttribute Scope scope, @PathVariable UUID id, Model model) {
        Endpoint endpoint = endpoints.get(scope.tenantId(), scope.requiredConsumer(), id);
        return form(scope, endpoint, Form.of(endpoint), Map.of(), model);
    }

    @PostMapping("/{id}/edit")
    String edit(@RequestAttribute Scope scope, @PathVariable UUID id,
            @RequestParam String url, @RequestParam String description,
            @RequestParam(defaultValue = "") String eventTypes, @RequestParam(required = false) @Nullable String events,
            Model model, HttpServletResponse response, RedirectAttributes redirect) {
        Endpoint endpoint = endpoints.get(scope.tenantId(), scope.requiredConsumer(), id);
        Form form = new Form(url, description, eventTypes, events);
        Map<String, String> errors = form.errors();
        if (errors.isEmpty()) {
            try {
                // an unchanged URL is no fresh start, so the failure counters must stay
                String newUrl = url.strip().equals(endpoint.url()) ? null : url.strip();
                // the form has said that they do not move to another server
                Map<String, @Nullable String> headers = new HashMap<>();
                if (newUrl != null) {
                    endpoint.headerNames().forEach(name -> headers.put(name, null));
                }
                endpoints.update(scope.tenantId(), scope.requiredConsumer(), id,
                        new EndpointService.Changes(newUrl, description.strip(), form.types(), null, null, headers, null));
                redirect.addFlashAttribute("notice", headers.isEmpty() ? "Changes saved."
                        : "Changes saved. If the new server wants to see headers too, add them again.");
                return "redirect:" + endpoint(scope, id);
            } catch (InvalidRequestException e) {
                errors.put("url", sentence(e.getMessage()));
            }
        }
        response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
        return form(scope, endpoint, form, errors, model);
    }

    @PostMapping("/{id}/test")
    String test(@RequestAttribute Scope scope, @PathVariable UUID id,
            @RequestParam(defaultValue = "") String example, RedirectAttributes redirect) {
        try {
            countSending(scope);
            return "redirect:" + scope.delivery(messages.sendTest(scope.tenantId(), scope.requiredConsumer(), id,
                    example.isEmpty() ? null : example).deliveryId());
        } catch (ConflictException | InvalidRequestException | TooManyRequestsException e) {
            redirect.addFlashAttribute("problem", sentence(e.getMessage()));
            return "redirect:" + endpoint(scope, id);
        } catch (MonthlyLimitException e) {
            // the plan of the company is no business of its customers
            redirect.addFlashAttribute("problem", scope.portal()
                    ? "Nothing can be sent at the moment. Please tell " + scope.customer().company() + "." : sentence(e.getMessage()));
            return "redirect:" + endpoint(scope, id);
        }
    }

    @PostMapping("/{id}/activate")
    String activate(@RequestAttribute Scope scope, @PathVariable UUID id, RedirectAttributes redirect) {
        return switchTo(scope, id, EndpointStatus.ACTIVE, "The endpoint is active again.", redirect);
    }

    @PostMapping("/{id}/pause")
    String pause(@RequestAttribute Scope scope, @PathVariable UUID id, RedirectAttributes redirect) {
        return switchTo(scope, id, EndpointStatus.PAUSED,
                "The endpoint is paused. New webhooks wait until you activate it.", redirect);
    }

    @PostMapping("/{id}/replay")
    String replay(@RequestAttribute Scope scope, @PathVariable UUID id,
            @RequestParam int hours, RedirectAttributes redirect) {
        if (!REPLAY_HOURS.contains(hours)) {
            throw new InvalidRequestException("unknown period");
        }
        try {
            countSending(scope);
        } catch (TooManyRequestsException e) {
            redirect.addFlashAttribute("problem", sentence(e.getMessage()));
            return "redirect:" + endpoint(scope, id);
        }
        int count = deliveries.replayFailed(scope.tenantId(), scope.requiredConsumer(), id, Instant.now().minus(Duration.ofHours(hours)));
        redirect.addFlashAttribute("notice", count == 0 ? "Nothing has failed in this period."
                : count == 1 ? "1 delivery is sent again." : count + " deliveries are sent again.");
        return "redirect:" + endpoint(scope, id);
    }

    @PostMapping("/{id}/rotate-secret")
    String rotateSecret(@RequestAttribute Scope scope, @PathVariable UUID id, @RequestParam int hours, Model model) {
        if (!OVERLAP_HOURS.contains(hours)) {
            throw new InvalidRequestException("unknown period");
        }
        String secret = endpoints.rotateSecret(scope.tenantId(), scope.requiredConsumer(), id, Duration.ofHours(hours));
        return secret(scope, endpoints.get(scope.tenantId(), scope.requiredConsumer(), id), secret, "New signing secret", model);
    }

    @PostMapping("/{id}/delete")
    String delete(@RequestAttribute Scope scope, @PathVariable UUID id, RedirectAttributes redirect) {
        endpoints.delete(scope.tenantId(), scope.requiredConsumer(), id);
        redirect.addFlashAttribute("notice", "Endpoint deleted.");
        return "redirect:" + scope.home(scope.requiredConsumer());
    }

    private void countSending(Scope scope) {
        if (scope.customer() != null) {
            portal.countSending(scope.customer());
        }
    }

    private static String endpoint(Scope scope, UUID id) {
        return scope.endpoint(scope.requiredConsumer(), id);
    }

    private String switchTo(Scope scope, UUID id, EndpointStatus status, String notice, RedirectAttributes redirect) {
        endpoints.update(scope.tenantId(), scope.requiredConsumer(), id, EndpointService.Changes.to(status));
        redirect.addFlashAttribute("notice", notice);
        return "redirect:" + endpoint(scope, id);
    }

    private String form(Scope scope, Endpoint endpoint, Form form, Map<String, String> errors, Model model) {
        Consumer consumer = consumers.get(scope.tenantId(), scope.requiredConsumer());
        model.addAttribute("consumer", consumer);
        model.addAttribute("endpoint", endpoint);
        model.addAttribute("form", form);
        List<EventType> list = catalogue.listFor(scope.tenantId(), consumer);
        List<String> fromSources = sources.list(scope.tenantId(), scope.requiredConsumer()).stream().map(Source::name).toList();
        model.addAttribute("choices", list.isEmpty() ? List.of() : EventChoice.of(list, fromSources, form.chosen()));
        model.addAttribute("sources", fromSources);
        model.addAttribute("errors", errors);
        return "endpoint-form";
    }

    private static String secret(Scope scope, Endpoint endpoint, String secret, String title, Model model) {
        model.addAttribute("consumerKey", scope.requiredConsumer());
        model.addAttribute("endpoint", endpoint);
        model.addAttribute("secret", secret);
        model.addAttribute("title", title);
        return "endpoint-secret";
    }

    /** The messages of the API start in lower case. */
    static String sentence(String message) {
        return Character.toUpperCase(message.charAt(0)) + message.substring(1) + ".";
    }
}
