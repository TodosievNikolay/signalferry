package io.github.todosievnikolay.signalferry.dashboard;

import io.github.todosievnikolay.signalferry.account.Role;
import io.github.todosievnikolay.signalferry.consumer.ConsumerService;
import io.github.todosievnikolay.signalferry.endpoint.Endpoint;
import io.github.todosievnikolay.signalferry.endpoint.EndpointService;
import io.github.todosievnikolay.signalferry.message.EventCatalogue;
import io.github.todosievnikolay.signalferry.message.EventTypes;
import io.github.todosievnikolay.signalferry.message.MessageService;
import io.github.todosievnikolay.signalferry.template.BodyTemplate;
import io.github.todosievnikolay.signalferry.template.Starter;
import io.github.todosievnikolay.signalferry.template.TemplateException;
import io.github.todosievnikolay.signalferry.web.HtmlController;
import jakarta.servlet.http.HttpServletResponse;
import java.util.ArrayList;
import java.util.List;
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

/** Where people write the template of an endpoint and see what it makes of an event. */
@HtmlController
@RequestMapping({"/app/consumers/{consumer}/endpoints/{id}/template", "/portal/endpoints/{id}/template"})
class TemplatePages {

    private static final String LATEST = "latest";
    private static final String TEST = "test";
    private static final String EXAMPLE = "example:";

    private final EndpointService endpoints;
    private final ConsumerService consumers;
    private final EventCatalogue catalogue;
    private final DashboardQueries queries;
    private final Ui ui;
    private final JsonMapper json;

    TemplatePages(EndpointService endpoints, ConsumerService consumers, EventCatalogue catalogue, DashboardQueries queries,
            Ui ui, JsonMapper json) {
        this.endpoints = endpoints;
        this.consumers = consumers;
        this.catalogue = catalogue;
        this.queries = queries;
        this.ui = ui;
        this.json = json;
    }

    /**
     * An event to try the template with.
     *
     * @param key what the form sends
     */
    public record Sample(String key, String label, UUID messageId, String body) {
    }

    @GetMapping
    @RequiresRole(Role.EDITOR)
    String show(@RequestAttribute Scope scope, @PathVariable UUID id, Model model) {
        Endpoint endpoint = find(scope, id);
        List<Sample> samples = samples(scope, endpoint);
        String template = endpoint.template();
        if (template == null) {
            Starter starter = Starter.of(endpoint.url()).orElse(null);
            model.addAttribute("suggested", starter);
            template = starter == null ? "" : starter.template(json, samples.getFirst().body());
        } else if (!template.contains("\n")) {
            // the API sends it in one line
            template = ui.pretty(template);
        }
        return page(scope, endpoint, template, samples, samples.getFirst(), model);
    }

    /** Changes nothing. app.js calls it while somebody is typing. */
    @PostMapping("/preview")
    String preview(@RequestAttribute Scope scope, @PathVariable UUID id, @RequestParam String template,
            @RequestParam(defaultValue = "") String event, @RequestParam(required = false) @Nullable Starter start, Model model) {
        Endpoint endpoint = find(scope, id);
        List<Sample> samples = samples(scope, endpoint);
        Sample sample = choose(samples, event);
        return page(scope, endpoint, start == null ? tidy(template) : start.template(json, sample.body()), samples, sample, model);
    }

    @PostMapping
    String save(@RequestAttribute Scope scope, @PathVariable UUID id, @RequestParam String template,
            @RequestParam(defaultValue = "") String event, Model model, HttpServletResponse response, RedirectAttributes redirect) {
        Endpoint endpoint = find(scope, id);
        try {
            endpoints.update(scope.tenantId(), scope.requiredConsumer(), id,
                    EndpointService.Changes.toTemplate(tidy(template)));
        } catch (TemplateException e) {
            response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
            List<Sample> samples = samples(scope, endpoint);
            return page(scope, endpoint, tidy(template), samples, choose(samples, event), model);
        }
        redirect.addFlashAttribute("notice", template.isBlank() ? "Events are sent as they are."
                : "The template is saved. Send a test event to see whether the receiver accepts it.");
        return "redirect:" + scope.endpoint(scope.requiredConsumer(), id);
    }

    /** Browsers send every line break as two characters but do not count them like that for the maximum length. */
    private static String tidy(String template) {
        return template.replace("\r\n", "\n").strip();
    }

    private Endpoint find(Scope scope, UUID id) {
        return endpoints.get(scope.tenantId(), scope.requiredConsumer(), id);
    }

    /** The most useful one comes first: something that this endpoint has really got. */
    private List<Sample> samples(Scope scope, Endpoint endpoint) {
        List<Sample> samples = new ArrayList<>();
        queries.latestEvent(endpoint.id()).ifPresent(event ->
                samples.add(new Sample(LATEST, "Latest event: " + event.eventType(), event.messageId(), event.body())));
        catalogue.listFor(scope.tenantId(), consumers.get(scope.tenantId(), scope.requiredConsumer())).stream()
                .filter(type -> type.example() != null && EventTypes.matches(endpoint.eventTypes(), type.name()))
                .forEach(type -> samples.add(new Sample(EXAMPLE + type.name(), "Example of " + type.name(), Ui.EXAMPLE_ID,
                        ui.exampleBody(type))));
        samples.add(new Sample(TEST, "Short test message", Ui.EXAMPLE_ID, MessageService.testBody(json, Ui.EXAMPLE_TIME)));
        return samples;
    }

    /** Something that was in the list a moment ago can be gone. */
    private static Sample choose(List<Sample> samples, String key) {
        return samples.stream().filter(sample -> sample.key().equals(key)).findFirst().orElse(samples.getFirst());
    }

    private String page(Scope scope, Endpoint endpoint, String template, List<Sample> samples, Sample sample, Model model) {
        model.addAttribute("consumer", consumers.get(scope.tenantId(), scope.requiredConsumer()));
        model.addAttribute("endpoint", endpoint);
        model.addAttribute("template", template);
        model.addAttribute("starters", Starter.values());
        model.addAttribute("samples", samples);
        model.addAttribute("sample", sample);
        if (!template.isEmpty()) {
            try {
                model.addAttribute("result", BodyTemplate.parse(json, template).apply(sample.body(), sample.messageId()));
            } catch (TemplateException e) {
                model.addAttribute("error", EndpointPages.sentence(e.getMessage()));
            }
        }
        return "endpoint-template";
    }
}
