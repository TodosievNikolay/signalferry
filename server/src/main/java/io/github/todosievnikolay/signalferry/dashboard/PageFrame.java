package io.github.todosievnikolay.signalferry.dashboard;

import io.github.todosievnikolay.signalferry.account.AccountService;
import io.github.todosievnikolay.signalferry.account.Member;
import io.github.todosievnikolay.signalferry.account.Role;
import io.github.todosievnikolay.signalferry.web.ForbiddenException;
import io.github.todosievnikolay.signalferry.web.SignedOutException;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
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

    PageFrame(AccountService accounts) {
        this.accounts = accounts;
    }

    /**
     * It runs before every page and every action. Removing a member ends the sessions that exist at that moment, but
     * somebody who is just signing in gets a new one a moment later. It must not work either.
     */
    @ModelAttribute
    void header(@AuthenticationPrincipal @Nullable Member member, Model model, HttpServletRequest request)
            throws ServletException {
        AccountService.Access access = member == null ? null : accounts.accessOf(member).orElse(null);
        if (access == null) {
            request.logout();
            throw new SignedOutException();
        }
        Role required = requiredRole(request);
        if (!access.role().includes(required)) {
            throw new ForbiddenException(required.canManage() ? "Only an owner of the team can do this."
                    : "You can look at everything, but only editors and owners can change something.");
        }
        model.addAttribute("member", member);
        model.addAttribute("company", access.company());
        model.addAttribute("role", access.role());
    }

    private static Role requiredRole(HttpServletRequest request) {
        RequiresRole rule = request.getAttribute(HandlerMapping.BEST_MATCHING_HANDLER_ATTRIBUTE) instanceof HandlerMethod handler
                ? handler.getMethodAnnotation(RequiresRole.class) : null;
        if (rule != null) {
            return rule.value();
        }
        return HttpMethod.GET.matches(request.getMethod()) || HttpMethod.HEAD.matches(request.getMethod())
                ? Role.VIEWER : Role.EDITOR;
    }
}
