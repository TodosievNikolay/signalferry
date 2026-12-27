package io.github.todosievnikolay.signalferry.dashboard;

import io.github.todosievnikolay.signalferry.account.Role;
import io.github.todosievnikolay.signalferry.condition.Condition;
import io.github.todosievnikolay.signalferry.condition.ConditionException;
import io.github.todosievnikolay.signalferry.condition.Conditions;
import io.github.todosievnikolay.signalferry.condition.Operator;
import io.github.todosievnikolay.signalferry.consumer.Consumer;
import io.github.todosievnikolay.signalferry.consumer.ConsumerService;
import io.github.todosievnikolay.signalferry.endpoint.Endpoint;
import io.github.todosievnikolay.signalferry.endpoint.EndpointService;
import io.github.todosievnikolay.signalferry.message.EventCatalogue;
import io.github.todosievnikolay.signalferry.message.EventTypes;
import io.github.todosievnikolay.signalferry.template.EventPath;
import io.github.todosievnikolay.signalferry.web.HtmlController;
import jakarta.servlet.http.HttpServletResponse;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpStatus;
import org.springframework.ui.Model;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** Where people choose events by their content and see which of the latest events would be sent. */
@HtmlController
@RequestMapping({"/app/consumers/{consumer}/endpoints/{id}/conditions", "/portal/endpoints/{id}/conditions"})
class ConditionPages {

    private static final int LATEST = 10;
    private static final int EXAMPLES = 10;
    private static final int SUGGESTIONS = 100;

    private final EndpointService endpoints;
    private final ConsumerService consumers;
    private final EventCatalogue catalogue;
    private final DashboardQueries queries;
    private final Ui ui;
    private final JsonMapper json;

    ConditionPages(EndpointService endpoints, ConsumerService consumers, EventCatalogue catalogue, DashboardQueries queries,
            Ui ui, JsonMapper json) {
        this.endpoints = endpoints;
        this.consumers = consumers;
        this.catalogue = catalogue;
        this.queries = queries;
        this.ui = ui;
        this.json = json;
    }

    /**
     * An event to try the conditions with.
     *
     * @param key       what the form sends
     * @param createdAt null for an example from the list of events
     */
    public record Sample(String key, String eventType, @Nullable Instant createdAt, String body) {
    }

    /** @param reason empty if it is sent */
    public record Result(Sample sample, boolean sent, String reason) {

        public Flag flag() {
            return sent ? Flag.GOOD : Flag.OFF;
        }
    }

    @GetMapping
    @RequiresRole(Role.EDITOR)
    String show(@RequestAttribute Scope scope, @PathVariable UUID id, Model model) {
        Endpoint endpoint = find(scope, id);
        return page(scope, endpoint, endpoint.conditions().stream().map(ConditionRow::of).toList(), "", null, model);
    }

    /** Changes nothing. app.js calls it while somebody is typing; without it, the buttons for the lines come here too. */
    @PostMapping("/preview")
    String preview(@RequestAttribute Scope scope, @PathVariable UUID id, @RequestParam MultiValueMap<String, String> form,
            @RequestParam(defaultValue = "") String event, @RequestParam(required = false) @Nullable Integer remove,
            Model model) {
        List<ConditionRow> rows = new ArrayList<>(ConditionRow.read(form));
        if (remove != null && remove >= 0 && remove < rows.size()) {
            rows.remove((int) remove);
        }
        if (form.containsKey("add")) {
            rows.add(ConditionRow.EMPTY);
        }
        return page(scope, find(scope, id), rows, event, null, model);
    }

    @PostMapping
    String save(@RequestAttribute Scope scope, @PathVariable UUID id, @RequestParam MultiValueMap<String, String> form,
            @RequestParam(defaultValue = "") String event, Model model, HttpServletResponse response, RedirectAttributes redirect) {
        List<ConditionRow> rows = ConditionRow.read(form);
        List<Condition> conditions = conditions(rows);
        try {
            endpoints.update(scope.tenantId(), scope.requiredConsumer(), id, EndpointService.Changes.toConditions(conditions));
        } catch (ConditionException e) {
            response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
            return page(scope, find(scope, id), rows, event, e, model);
        }
        redirect.addFlashAttribute("notice", conditions.isEmpty() ? "The content of an event does not matter any more."
                : "The conditions are saved. From now on, only events that fulfil them are sent.");
        return "redirect:" + scope.endpoint(scope.requiredConsumer(), id);
    }

    private static List<Condition> conditions(List<ConditionRow> rows) {
        return rows.stream().filter(row -> !row.isEmpty()).map(ConditionRow::condition).toList();
    }

    private Endpoint find(Scope scope, UUID id) {
        return endpoints.get(scope.tenantId(), scope.requiredConsumer(), id);
    }

    /** What has really happened comes first. Examples follow for events that have not happened lately. */
    private List<Sample> samples(Scope scope, Endpoint endpoint) {
        Consumer consumer = consumers.get(scope.tenantId(), scope.requiredConsumer());
        List<Sample> samples = new ArrayList<>();
        queries.latestEvents(consumer.id(), endpoint.eventTypes(), LATEST).forEach(event ->
                samples.add(new Sample(event.messageId().toString(), event.eventType(), event.createdAt(), event.body())));
        Set<String> known = samples.stream().map(Sample::eventType).collect(Collectors.toSet());
        catalogue.listFor(scope.tenantId(), consumer).stream()
                .filter(type -> type.example() != null && !known.contains(type.name())
                        && EventTypes.matches(endpoint.eventTypes(), type.name()))
                .limit(EXAMPLES)
                .forEach(type -> samples.add(new Sample("example:" + type.name(), type.name(), null, ui.exampleBody(type))));
        return samples;
    }

    /** @param refused why the conditions could not be saved; null if nobody has tried */
    private String page(Scope scope, Endpoint endpoint, List<ConditionRow> rows, String event,
            @Nullable ConditionException refused, Model model) {
        List<Sample> samples = samples(scope, endpoint);
        List<JsonNode> payloads = samples.stream().map(sample -> json.readTree(sample.body()).path("data")).toList();
        Set<String> fields = new LinkedHashSet<>();
        payloads.forEach(payload -> EventPath.collect(payload, "data", fields, SUGGESTIONS));
        model.addAttribute("consumer", consumers.get(scope.tenantId(), scope.requiredConsumer()));
        model.addAttribute("endpoint", endpoint);
        model.addAttribute("rows", rows.isEmpty() ? List.of(ConditionRow.EMPTY) : rows);
        model.addAttribute("operators", Operator.values());
        model.addAttribute("fields", fields);
        model.addAttribute("samples", samples);
        // something that was in the list a moment ago can be gone
        model.addAttribute("sample", samples.stream().filter(sample -> sample.key().equals(event)).findFirst()
                .orElse(samples.isEmpty() ? null : samples.getFirst()));
        try {
            Conditions conditions = Conditions.of(conditions(rows));
            List<Result> results = new ArrayList<>();
            for (int i = 0; i < samples.size(); i++) {
                Conditions.Verdict verdict = conditions.check(payloads.get(i));
                Condition broken = verdict.broken();
                results.add(new Result(samples.get(i), broken == null,
                        broken == null ? "" : broken.field() + " is " + verdict.actual()));
            }
            model.addAttribute("results", results);
        } catch (ConditionException e) {
            model.addAttribute("error", EndpointPages.sentence(e.getMessage()));
        }
        if (refused != null) {
            model.addAttribute("error", EndpointPages.sentence(refused.getMessage()));
        }
        return "endpoint-conditions";
    }
}
