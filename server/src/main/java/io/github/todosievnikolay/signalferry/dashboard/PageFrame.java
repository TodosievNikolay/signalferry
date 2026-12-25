package io.github.todosievnikolay.signalferry.dashboard;

import io.github.todosievnikolay.signalferry.account.AccountService;
import io.github.todosievnikolay.signalferry.account.Member;
import io.github.todosievnikolay.signalferry.account.Role;
import io.github.todosievnikolay.signalferry.message.EventCatalogue;
import io.github.todosievnikolay.signalferry.portal.PortalUser;
import io.github.todosievnikolay.signalferry.web.ForbiddenException;
import io.github.todosievnikolay.signalferry.web.SecondFactorMissingException;
import io.github.todosievnikolay.signalferry.web.SignedOutException;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import java.lang.annotation.Annotation;
import java.util.Map;
import org.jspecify.annotations.Nullable;
import org.springframework.http.HttpMethod;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.ui.Model;
import org.springframework.web.bind.annotation.ControllerAdvice;
import org.springframework.web.bind.annotation.ModelAttribute;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.HandlerMapping;

/** What the header of every page needs, and who may open it. */
@ControllerAdvice(basePackageClasses = PageFrame.class)
class PageFrame {

    private final AccountService accounts;
    private final EventCatalogue catalogue;

    PageFrame(AccountService accounts, EventCatalogue catalogue) {
        this.accounts = accounts;
        this.catalogue = catalogue;
    }

    /**
     * It runs before every page and every action. Removing a member ends the sessions that exist at that moment, but
     * somebody who is just signing in gets a new one a moment later. It must not work either.
     */
    @ModelAttribute
    void header(@AuthenticationPrincipal @Nullable Object user, Model model, HttpServletRequest request)
            throws ServletException {
        if (user instanceof PortalUser customer) {
            model.addAttribute("company", customer.company());
            // a customer may do everything with its own endpoints and nothing else exists in the portal
            model.addAttribute("role", Role.EDITOR);
            // an empty page would only be embarrassing for the company
            model.addAttribute("hasEvents", !catalogue.isEmpty(customer.tenantId()));
            request.setAttribute("scope", Scope.of(customer));
            return;
        }
        Member member = user instanceof Member ? (Member) user : null;
        AccountService.Access access = member == null ? null : accounts.accessOf(member).orElse(null);
        if (access == null) {
            request.logout();
            throw new SignedOutException();
        }
        if (access.owesSecondFactor() && annotation(request, OpenWithoutSecondFactor.class) == null) {
            throw new SecondFactorMissingException();
        }
        Role required = requiredRole(request);
        if (!access.role().includes(required)) {
            throw new ForbiddenException(required.canManage() ? "Only an owner of the team can do this."
                    : "You can look at everything, but only editors and owners can change something.");
        }
        model.addAttribute("member", member);
        model.addAttribute("company", access.company());
        model.addAttribute("role", access.role());
        model.addAttribute("secondFactorRequired", access.secondFactorRequired());
        model.addAttribute("owesSecondFactor", access.owesSecondFactor());
        request.setAttribute("scope", new Scope(member.tenantId(), consumerInPath(request), null));
    }

    private static @Nullable String consumerInPath(HttpServletRequest request) {
        return request.getAttribute(HandlerMapping.URI_TEMPLATE_VARIABLES_ATTRIBUTE) instanceof Map<?, ?> variables
                ? (String) variables.get("consumer") : null;
    }

    private static Role requiredRole(HttpServletRequest request) {
        RequiresRole rule = annotation(request, RequiresRole.class);
        if (rule != null) {
            return rule.value();
        }
        return HttpMethod.GET.matches(request.getMethod()) || HttpMethod.HEAD.matches(request.getMethod())
                ? Role.VIEWER : Role.EDITOR;
    }

    private static <A extends Annotation> @Nullable A annotation(HttpServletRequest request, Class<A> type) {
        return request.getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE) instanceof HandlerMethod handler
                ? handler.getMethodAnnotation(type) : null;
    }
}
