package io.github.todosievnikolay.signalferry.dashboard;

import io.github.todosievnikolay.signalferry.account.Role;
import io.github.todosievnikolay.signalferry.message.EventCatalogue;
import io.github.todosievnikolay.signalferry.message.EventType;
import io.github.todosievnikolay.signalferry.message.EventTypes;
import io.github.todosievnikolay.signalferry.web.ConflictException;
import io.github.todosievnikolay.signalferry.web.HtmlController;
import io.github.todosievnikolay.signalferry.web.InvalidRequestException;
import io.github.todosievnikolay.signalferry.web.NotFoundException;
import jakarta.servlet.http.HttpServletResponse;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestAttribute;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.servlet.mvc.support.RedirectAttributes;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/** The list of events. The team writes it, and customers read it in the portal. */
@HtmlController
class EventTypePages {

    private final EventCatalogue catalogue;
    private final JsonMapper json;

    EventTypePages(EventCatalogue catalogue, JsonMapper json) {
        this.catalogue = catalogue;
        this.json = json;
    }

    /** What people typed, kept as it is so that a mistake can be corrected. */
    public record Form(String name, String description, String example) {
    }

    @GetMapping({"/app/events", "/portal/events"})
    String list(@RequestAttribute Scope scope, Model model) {
        model.addAttribute("types", catalogue.list(scope.tenantId()));
        model.addAttribute("missing", scope.portal() ? List.of() : catalogue.missing(scope.tenantId()));
        return "events";
    }

    @GetMapping("/app/events/new")
    @RequiresRole(Role.EDITOR)
    String create(@RequestParam(defaultValue = "") String name, Model model) {
        return form(new Form(name, "", ""), true, Map.of(), model);
    }

    @PostMapping("/app/events/new")
    String create(@RequestAttribute Scope scope, @RequestParam String name, @RequestParam String description,
            @RequestParam String example, Model model, HttpServletResponse response, RedirectAttributes redirect) {
        return save(scope, new Form(name.strip(), description, example), true, model, response, redirect);
    }

    @GetMapping("/app/events/{name}/edit")
    @RequiresRole(Role.EDITOR)
    String edit(@RequestAttribute Scope scope, @PathVariable String name, Model model) {
        EventType type = find(scope, name);
        return form(new Form(type.name(), type.description(), type.example() == null ? "" : Ui.pretty(json, type.example())),
                false, Map.of(), model);
    }

    @PostMapping("/app/events/{name}/edit")
    String edit(@RequestAttribute Scope scope, @PathVariable String name, @RequestParam String description,
            @RequestParam String example, Model model, HttpServletResponse response, RedirectAttributes redirect) {
        find(scope, name);
        return save(scope, new Form(name, description, example), false, model, response, redirect);
    }

    @PostMapping("/app/events/{name}/delete")
    String delete(@RequestAttribute Scope scope, @PathVariable String name, RedirectAttributes redirect) {
        catalogue.delete(scope.tenantId(), name);
        redirect.addFlashAttribute("notice", name + " is no longer in the list.");
        return "redirect:/app/events";
    }

    private String save(Scope scope, Form form, boolean create, Model model, HttpServletResponse response,
            RedirectAttributes redirect) {
        Map<String, String> errors = new HashMap<>();
        if (form.name().length() > EventTypes.MAX_LENGTH || !form.name().matches(EventTypes.NAME_PATTERN)) {
            errors.put("name", "Use letters, digits, dashes and underscores, with dots between the words, like order.created.");
        } else if (create && catalogue.find(scope.tenantId(), form.name()).isPresent()) {
            // the API would replace it; in a form that is more likely a mistake
            errors.put("name", "This event is already in the list.");
        }
        if (form.description().length() > EventCatalogue.MAX_DESCRIPTION || form.description().indexOf('\0') >= 0) {
            errors.put("description", EventCatalogue.MAX_DESCRIPTION + " characters are the limit.");
        }
        JsonNode example = null;
        try {
            example = form.example().isBlank() ? null : json.readTree(form.example());
        } catch (JacksonException e) {
            // too many levels are the only mistake without a place
            errors.put("example", e.getLocation() == null ? "The example has too many levels."
                    : "This is not JSON. Look at line " + e.getLocation().getLineNr() + ".");
        }
        if (errors.isEmpty()) {
            try {
                catalogue.put(scope.tenantId(), form.name(), form.description().strip(), example);
                redirect.addFlashAttribute("notice", form.name() + (create ? " is now in the list." : " is saved."));
                return "redirect:/app/events";
            } catch (InvalidRequestException e) {
                errors.put("example", EndpointPages.sentence(e.getMessage()));
            } catch (ConflictException e) {
                errors.put("form", EndpointPages.sentence(e.getMessage()));
            }
        }
        response.setStatus(HttpStatus.UNPROCESSABLE_CONTENT.value());
        return form(form, create, errors, model);
    }

    private EventType find(Scope scope, String name) {
        return catalogue.find(scope.tenantId(), name).orElseThrow(() -> new NotFoundException("event type"));
    }

    private static String form(Form form, boolean create, Map<String, String> errors, Model model) {
        model.addAttribute("form", form);
        model.addAttribute("create", create);
        model.addAttribute("errors", errors);
        return "event-form";
    }
}
